package org.audoiboo.tracker

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import org.audoiboo.tracker.plugin.NetworkProxyConfig
import org.audoiboo.tracker.plugin.NetworkProxyType

/** Pure network fallback and proxy-auth rules for managed archive downloads. */
internal object DownloadNetworkFallbackPolicy {
    fun sanitizeReferer(referer: String): String? {
        val trimmed = referer.trim()
        if (trimmed.isEmpty() || trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null
        return trimmed.toHttpUrlOrNull()
            ?.newBuilder()
            ?.fragment(null)
            ?.username("")
            ?.password("")
            ?.build()
            ?.toString()
            ?.takeIf { value -> value.all { it.code in 0x20..0x7E } }
    }

    fun shouldRetryViaProxy(error: Throwable, proxy: NetworkProxyConfig): Boolean {
        if (!proxy.isUsable) return false
        return generateSequence(error) { it.cause }.any {
            it is UnknownHostException ||
                it is SocketException ||
                it is SocketTimeoutException
        }
    }

    fun shouldSendProxyAuth(existingProxyAuthHeader: String?, proxy: NetworkProxyConfig): Boolean =
        existingProxyAuthHeader == null &&
            proxy.isUsable &&
            proxy.type == NetworkProxyType.HTTP &&
            proxy.username.isNotBlank()
}

/** OkHttp download transport with cross-protocol redirects and optional proxy fallback. */
internal object DownloadHttpClient {
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome Mobile Safari/537.36"
    private const val CONNECT_TIMEOUT_SECONDS = 20L
    private const val READ_TIMEOUT_SECONDS = 30L

    private val directClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun openStream(
        url: String,
        referer: String,
        rangeStart: Long,
        proxyConfig: NetworkProxyConfig
    ): Response {
        val request = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", USER_AGENT)
            .apply {
                DownloadNetworkFallbackPolicy.sanitizeReferer(referer)?.let { header("Referer", it) }
                if (rangeStart > 0L) header("Range", "bytes=$rangeStart-")
            }
            .build()

        return try {
            directClient.newCall(request).execute()
        } catch (directError: IOException) {
            val cleanProxy = proxyConfig.sanitized()
            if (!DownloadNetworkFallbackPolicy.shouldRetryViaProxy(directError, cleanProxy)) {
                throw directError
            }
            buildProxyClient(cleanProxy).newCall(request).execute()
        }
    }

    private fun buildProxyClient(config: NetworkProxyConfig): OkHttpClient {
        val proxyType = when (config.type) {
            NetworkProxyType.HTTP -> Proxy.Type.HTTP
            NetworkProxyType.SOCKS5 -> Proxy.Type.SOCKS
        }
        val proxy = Proxy(proxyType, InetSocketAddress.createUnresolved(config.host, config.port))
        val builder = directClient.newBuilder().proxy(proxy)
        if (config.type == NetworkProxyType.HTTP && config.username.isNotBlank()) {
            builder.proxyAuthenticator(object : Authenticator {
                override fun authenticate(route: Route?, response: Response): Request? {
                    if (!DownloadNetworkFallbackPolicy.shouldSendProxyAuth(
                            existingProxyAuthHeader = response.request.header("Proxy-Authorization"),
                            proxy = config
                        )
                    ) {
                        return null
                    }
                    return response.request.newBuilder()
                        .header("Proxy-Authorization", Credentials.basic(config.username, config.password))
                        .build()
                }
            })
        }
        return builder.build()
    }
}
