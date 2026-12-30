package org.audoiboo.tracker.plugin

import android.webkit.CookieManager
import org.jsoup.Connection
import org.jsoup.Jsoup
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException

/**
 * Production transport used by the plugin sandbox. It performs exactly one HTTP hop and never
 * follows redirects itself; PluginSandboxSession validates every redirect target before another
 * request is made. This keeps undeclared hosts unreachable even through server redirects.
 *
 * Network recovery order is deliberately conservative: system route first, DoH only for actual
 * name-resolution failures, then an explicitly configured proxy for DNS/IP/route blocks. TLS is
 * never downgraded and target URLs keep their original host names.
 */
data class PluginHttpBinaryResponse(
    val statusCode: Int,
    val finalUrl: String,
    val body: ByteArray,
    val headers: Map<String, List<String>> = emptyMap()
)

object HostPluginHttpTransport : PluginHttpTransport {
    private const val DEFAULT_USER_AGENT = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"
    private const val DEFAULT_TIMEOUT_MS = 20_000
    private const val FANTLAB_TIMEOUT_MS = 6_000
    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

    @Volatile
    private var browserUserAgent: String? = null

    fun updateBrowserUserAgent(value: String?) {
        browserUserAgent = value?.trim()?.takeIf { it.isNotBlank() }
    }

    override fun get(request: PluginHttpRequest, maxResponseBytes: Long): PluginHttpResponse =
        executeSingleHop(
            request = request,
            maxResponseBytes = maxResponseBytes,
            directMapper = { response, headers ->
                PluginHttpResponse(
                    statusCode = response.statusCode(),
                    finalUrl = response.url().toString(),
                    body = response.body(),
                    headers = headers
                )
            },
            dohFetcher = { req, maxBytes, ua, origin, cookies, timeout ->
                DohHttpFallback.get(req, maxBytes, ua, origin, cookies, timeout)
            },
            proxyFetcher = { req, maxBytes, ua, origin, cookies, cfg, timeout ->
                ProxyHttpFallback.get(req, maxBytes, ua, origin, cookies, cfg, timeout)
            },
            headersOf = { it.headers },
            statusOf = { it.statusCode },
            lengthOf = { it.body.length }
        )

    fun getBytes(request: PluginHttpRequest, maxResponseBytes: Long): PluginHttpBinaryResponse =
        executeSingleHop(
            request = request,
            maxResponseBytes = maxResponseBytes,
            directMapper = { response, headers ->
                PluginHttpBinaryResponse(
                    statusCode = response.statusCode(),
                    finalUrl = response.url().toString(),
                    body = response.bodyAsBytes(),
                    headers = headers
                )
            },
            dohFetcher = { req, maxBytes, ua, origin, cookies, timeout ->
                DohHttpFallback.getBytes(req, maxBytes, ua, origin, cookies, timeout)
            },
            proxyFetcher = { req, maxBytes, ua, origin, cookies, cfg, timeout ->
                ProxyHttpFallback.getBytes(req, maxBytes, ua, origin, cookies, cfg, timeout)
            },
            headersOf = { it.headers },
            statusOf = { it.statusCode },
            lengthOf = { it.body.size }
        )

    fun getWithRedirects(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxResponseBytes: Long = 8L * 1024L * 1024L,
        maxRedirects: Int = 8
    ): PluginHttpResponse = followRedirects(
        startUrl = url,
        headers = headers,
        maxRedirects = maxRedirects,
        fetch = { currentUrl, hopHeaders -> get(PluginHttpRequest(currentUrl, hopHeaders), maxResponseBytes) },
        statusOf = { it.statusCode },
        finalUrlOf = { it.finalUrl },
        headersOf = { it.headers }
    )

    fun getBytesWithRedirects(
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxResponseBytes: Long = 64L * 1024L * 1024L,
        maxRedirects: Int = 8
    ): PluginHttpBinaryResponse = followRedirects(
        startUrl = url,
        headers = headers,
        maxRedirects = maxRedirects,
        fetch = { currentUrl, hopHeaders -> getBytes(PluginHttpRequest(currentUrl, hopHeaders), maxResponseBytes) },
        statusOf = { it.statusCode },
        finalUrlOf = { it.finalUrl },
        headersOf = { it.headers }
    )

    internal fun <T> followRedirects(
        startUrl: String,
        headers: Map<String, String>,
        maxRedirects: Int,
        fetch: (String, Map<String, String>) -> T,
        statusOf: (T) -> Int,
        finalUrlOf: (T) -> String,
        headersOf: (T) -> Map<String, List<String>>
    ): T {
        var currentUrl = startUrl
        var currentHeaders = headers
        var redirects = 0
        while (true) {
            val response = fetch(currentUrl, currentHeaders)
            if (statusOf(response) !in REDIRECT_CODES || redirects >= maxRedirects) {
                return response
            }
            val location = headersOf(response).entries
                .firstOrNull { it.key.equals("location", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: return response
            val nextUrl = SafeUri.resolve(finalUrlOf(response), location) ?: return response
            val nextUri = SafeUri.parse(nextUrl) ?: return response
            if (nextUri.scheme?.lowercase() !in setOf("http", "https")) return response
            val prevHost = SafeUri.parse(finalUrlOf(response))?.host?.lowercase()
            val nextHost = nextUri.host?.lowercase()
            if (prevHost != null && nextHost != null && prevHost != nextHost) {
                currentHeaders = currentHeaders.filterKeys {
                    !it.equals("Authorization", ignoreCase = true) && !it.equals("Cookie", ignoreCase = true)
                }
            }
            currentUrl = nextUrl
            redirects++
        }
    }

    private fun <T> executeSingleHop(
        request: PluginHttpRequest,
        maxResponseBytes: Long,
        directMapper: (Connection.Response, Map<String, List<String>>) -> T,
        dohFetcher: (PluginHttpRequest, Long, String, String?, String?, Int) -> T,
        proxyFetcher: (PluginHttpRequest, Long, String, String?, String?, NetworkProxyConfig, Int) -> T,
        headersOf: (T) -> Map<String, List<String>>,
        statusOf: (T) -> Int,
        lengthOf: (T) -> Int
    ): T {
        val parsedUri = SafeUri.parse(request.url)
        val requestHost = parsedUri?.host.orEmpty()
        val timeoutMs = requestTimeoutMs(request.url)
        val origin = parsedUri?.let { uri ->
            if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) "${uri.scheme}://${uri.host}/" else null
        }
        val cookies = runCatching { CookieManager.getInstance().getCookie(request.url) }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        val userAgent = browserUserAgent ?: DEFAULT_USER_AGENT

        fun execute(recoveryAttempt: Boolean): Connection.Response {
            val connection = Jsoup.connect(request.url)
                .userAgent(userAgent)
                .header("Accept-Language", "ru-RU,ru;q=0.9,uk;q=0.8,en;q=0.6")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .timeout(timeoutMs)
                .maxBodySize(maxResponseBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                .followRedirects(false)
                .ignoreContentType(true)
                .ignoreHttpErrors(true)
                .headers(request.headers)
                .method(Connection.Method.GET)

            if (recoveryAttempt) {
                if (request.headers.keys.none { it.equals("Connection", ignoreCase = true) }) {
                    connection.header("Connection", "close")
                }
                if (request.headers.keys.none { it.equals("Accept-Encoding", ignoreCase = true) }) {
                    connection.header("Accept-Encoding", "identity")
                }
            }

            if (!origin.isNullOrBlank() && request.headers.keys.none { it.equals("Referer", ignoreCase = true) }) {
                connection.referrer(origin)
            }
            if (!cookies.isNullOrBlank() && request.headers.keys.none { it.equals("Cookie", ignoreCase = true) }) {
                connection.header("Cookie", cookies)
            }
            return connection.execute()
        }

        val directResult = runCatching {
            try {
                execute(recoveryAttempt = false)
            } catch (t: Throwable) {
                if (!shouldRetryTruncatedResponse(t)) throw t
                SeriesDiagnosticLog.w("NET RETRY truncated-response host=$requestHost url=${request.url}")
                execute(recoveryAttempt = true)
            }
        }

        directResult.getOrNull()?.let { response ->
            val headers = response.multiHeaders().mapValues { (_, values) -> values.toList() }
            storeCookies(request.url, headers)
            return directMapper(response, headers)
        }

        val directError = directResult.exceptionOrNull() ?: error("Missing network error")
        if (!isNetworkFailure(directError)) throw directError

        var lastError: Throwable = directError
        if (shouldRetryWithDoh(directError)) {
            SeriesDiagnosticLog.w("NET RETRY doh host=$requestHost reason=${networkFailureName(directError)} url=${request.url}")
            val dohResult = runCatching {
                dohFetcher(request, maxResponseBytes, userAgent, origin, cookies, timeoutMs)
            }
            dohResult.getOrNull()?.let { fallback ->
                storeCookies(request.url, headersOf(fallback))
                SeriesDiagnosticLog.i("NET DOH GET ${request.url} -> ${statusOf(fallback)}, ${lengthOf(fallback)}b")
                return fallback
            }
            lastError = dohResult.exceptionOrNull() ?: lastError
        }

        val proxy = NetworkFallbackSettings.current()
        if (proxy.isUsable && shouldRetryWithProxy(lastError)) {
            SeriesDiagnosticLog.w(
                "NET RETRY proxy type=${proxy.type.name} proxy=${proxy.host}:${proxy.port} " +
                    "target=$requestHost reason=${networkFailureName(lastError)}"
            )
            val fallback = proxyFetcher(request, maxResponseBytes, userAgent, origin, cookies, proxy, timeoutMs)
            storeCookies(request.url, headersOf(fallback))
            SeriesDiagnosticLog.i("NET PROXY GET ${request.url} -> ${statusOf(fallback)}, ${lengthOf(fallback)}b")
            return fallback
        }

        throw lastError
    }

    private fun storeCookies(url: String, headers: Map<String, List<String>>) {
        runCatching {
            headers.entries
                .firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }
                ?.value
                .orEmpty()
                .forEach { value -> CookieManager.getInstance().setCookie(url, value) }
            CookieManager.getInstance().flush()
        }
    }

    internal fun requestTimeoutMs(url: String): Int {
        val host = runCatching { URI(url).host }.getOrNull().orEmpty()
        return if (host.equals("api.fantlab.ru", ignoreCase = true)) FANTLAB_TIMEOUT_MS else DEFAULT_TIMEOUT_MS
    }

    internal fun shouldRetryTruncatedResponse(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { it is EOFException }

    /** DoH changes name resolution only; retrying an already-resolved blocked IP through DoH wastes time. */
    internal fun shouldRetryWithDoh(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any { it is UnknownHostException }

    internal fun shouldRetryWithProxy(error: Throwable): Boolean = isNetworkFailure(error)

    internal fun isNetworkFailure(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any {
            it is UnknownHostException ||
                it is SocketException ||
                it is SocketTimeoutException
        }

    internal fun networkFailureName(error: Throwable): String =
        generateSequence(error) { it.cause }
            .firstOrNull {
                it is UnknownHostException ||
                    it is SocketException ||
                    it is SocketTimeoutException
            }
            ?.javaClass
            ?.simpleName
            ?: error.javaClass.simpleName
}
