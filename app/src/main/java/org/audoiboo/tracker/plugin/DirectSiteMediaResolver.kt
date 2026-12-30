package org.audoiboo.tracker.plugin

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * Host-owned direct media resolver for sites that expose a complete player playlist.
 * The site-specific formats were verified against the live players; callers keep their
 * existing WebView/sequential resolvers as a fallback when a site changes.
 */
object DirectSiteMediaResolver {
    data class Result(val mediaUrls: List<String>, val diagnostics: List<String>)

    fun resolve(manifest: PluginPackageManifest, pageUrl: String): Result? =
        resolveWithFetcher(manifest, pageUrl, ::get)

    internal fun resolveWithFetcher(
        manifest: PluginPackageManifest,
        pageUrl: String,
        fetcher: (String, Map<String, String>) -> PluginHttpResponse?
    ): Result? = runCatching {
        when (manifest.id) {
            "baza-knig" -> resolveBaza(manifest, pageUrl, fetcher)
            "knigavuhe" -> resolveKnigavuhe(manifest, pageUrl, fetcher)
            "izib" -> resolveIzib(manifest, pageUrl, fetcher)
            "lis10book" -> resolveLis10book(manifest, pageUrl, fetcher)
            "poleknig" -> resolvePoleknig(manifest, pageUrl, fetcher)
            else -> null
        }
    }.getOrNull()?.takeIf { it.mediaUrls.isNotEmpty() }

    private fun resolveBaza(
        manifest: PluginPackageManifest,
        pageUrl: String,
        fetcher: (String, Map<String, String>) -> PluginHttpResponse?
    ): Result? {
        val page = fetcher(pageUrl, emptyMap()) ?: return null
        if (page.statusCode !in 200..299) return null
        val playlistUrl = extractBazaPlaylistUrl(page.body, page.finalUrl) ?: return null
        if (!hostAllowed(playlistUrl, manifest.permissions.effectiveDownloadHosts + setOf("redirectto.cc"))) return null
        val playlist = fetcher(playlistUrl, emptyMap()) ?: return null
        if (playlist.statusCode !in 200..299) return null
        val urls = BazaPlaylistPolicy.extract(
            responseBody = playlist.body,
            baseUrl = playlist.finalUrl,
            allowedHosts = manifest.permissions.effectiveDownloadHosts
        )
        if (urls.isEmpty()) return null
        return Result(urls, listOf(
            "baza-playlist-url=${playlistUrl.take(500)}",
            "baza-playlist=${urls.size}",
            "media=${urls.size}"
        ))
    }

    private fun resolveKnigavuhe(
        manifest: PluginPackageManifest,
        pageUrl: String,
        fetcher: (String, Map<String, String>) -> PluginHttpResponse?
    ): Result? {
        val page = fetcher(pageUrl, emptyMap()) ?: return null
        if (page.statusCode !in 200..299) return null

        extractKnigavuheMergedPlaylist(page.body)?.let { merged ->
            val urls = extractKnigavuheUrls(manifest, merged, page.finalUrl)
            if (urls.isNotEmpty()) {
                return Result(urls, listOf(
                    "knigavuhe-source=page-merged-playlist",
                    "knigavuhe-merged=${merged.length()}",
                    "media=${urls.size}"
                ))
            }
        }

        val bookId = extractKnigavuheBookId(page.body) ?: return null
        val origin = SafeUri.parse(page.finalUrl) ?: return null
        val base = "${origin.scheme}://${origin.authority}"
        val playUrl = "$base/play/id/$bookId"
        val playResponse = fetcher(
            playUrl,
            mapOf(
                "X-Requested-With" to "XMLHttpRequest",
                "Accept" to "application/json,text/plain,*/*"
            )
        )
        if (playResponse != null && playResponse.statusCode in 200..299) {
            val urls = extractJsonMedia(playResponse.body, playResponse.finalUrl)
                .filter { isHttpMedia(it) && hostAllowed(it, manifest.permissions.effectiveDownloadHosts) }
                .distinct()
            if (urls.isNotEmpty()) {
                return Result(urls, listOf(
                    "knigavuhe-source=play-api",
                    "knigavuhe-book-id=$bookId",
                    "knigavuhe-play-url=$playUrl",
                    "media=${urls.size}"
                ))
            }
        }

        val apiUrl = "$base/ajax/book_data/$bookId/"
        val response = fetcher(apiUrl, emptyMap()) ?: return null
        if (response.statusCode !in 200..299) return null
        val root = runCatching { JSONArray(response.body) }.getOrNull()
        val init = root?.optJSONObject(1)?.optJSONObject("result")?.optJSONObject("init_data")
        val shortCount = init?.optJSONArray("playlist")?.length() ?: 0
        val merged = init?.optJSONArray("merged_playlist")
        if (merged != null) {
            val urls = extractKnigavuheUrls(manifest, merged, response.finalUrl)
            if (urls.isNotEmpty()) {
                return Result(urls, listOf(
                    "knigavuhe-source=ajax-book-data",
                    "knigavuhe-book-id=$bookId",
                    "knigavuhe-playlist=$shortCount",
                    "knigavuhe-merged=${merged.length()}",
                    "media=${urls.size}"
                ))
            }
        }

        val generic = extractJsonMedia(response.body, response.finalUrl)
            .filter { isHttpMedia(it) && hostAllowed(it, manifest.permissions.effectiveDownloadHosts) }
            .distinct()
        return generic.takeIf { it.isNotEmpty() }?.let {
            Result(it, listOf(
                "knigavuhe-source=ajax-generic",
                "knigavuhe-book-id=$bookId",
                "media=${it.size}"
            ))
        }
    }

    private fun extractKnigavuheUrls(
        manifest: PluginPackageManifest,
        merged: JSONArray,
        baseUrl: String
    ): List<String> = buildList {
        for (i in 0 until merged.length()) {
            when (val item = merged.opt(i)) {
                is JSONObject -> {
                    if (item.optInt("error", 0) != 0) continue
                    val raw = firstHttpString(item, "url", "src", "file")
                        ?: listOf("url", "src", "file", "path")
                            .asSequence()
                            .map { item.optString(it).trim().replace("\\/", "/") }
                            .firstOrNull { it.isNotBlank() }
                    val url = resolveUrl(baseUrl, raw) ?: continue
                    if (isHttpMedia(url) && hostAllowed(url, manifest.permissions.effectiveDownloadHosts)) add(url)
                }
                is String -> {
                    val url = resolveUrl(baseUrl, item) ?: continue
                    if (isHttpMedia(url) && hostAllowed(url, manifest.permissions.effectiveDownloadHosts)) add(url)
                }
            }
        }
    }.distinct()

    private fun resolveIzib(
        manifest: PluginPackageManifest,
        pageUrl: String,
        fetcher: (String, Map<String, String>) -> PluginHttpResponse?
    ): Result? {
        val page = fetcher(pageUrl, emptyMap()) ?: return null
        if (page.statusCode !in 200..299) return null
        val configText = extractBalancedObjectAfter(page.body, "new XSPlayer(") ?: return null
        val cfg = runCatching { JSONObject(configText) }.getOrElse {
            JSONObject(sanitizeJsObjectLiteral(configText))
        }
        val tracks = cfg.optJSONArray("tracks") ?: return null
        val urls = IzibXsPlayerPolicy.extract(
            config = cfg,
            pageUrl = page.finalUrl,
            allowedHosts = manifest.permissions.effectiveDownloadHosts
        )
        if (urls.isEmpty()) return null
        return Result(urls, listOf(
            "izib-xsplayer-tracks=${tracks.length()}",
            "izib-xsplayer-tolerant=true",
            "media=${urls.size}"
        ))
    }

    private fun resolveLis10book(
        manifest: PluginPackageManifest,
        pageUrl: String,
        fetcher: (String, Map<String, String>) -> PluginHttpResponse?
    ): Result? {
        val uri = SafeUri.parse(pageUrl) ?: return null
        val match = Regex("^/audio/([^/]+)/?").find(uri.path.orEmpty()) ?: return null
        val slug = match.groupValues[1]
        val apiUrl = "${uri.scheme}://${uri.authority}/api/p/$slug"
        val response = fetcher(apiUrl, emptyMap()) ?: return null
        if (response.statusCode !in 200..299) return null
        val ordered = Lis10BookPlaylistPolicy.extract(
            responseBody = response.body,
            baseUrl = response.finalUrl,
            allowedHosts = manifest.permissions.effectiveDownloadHosts
        )
        if (ordered.isEmpty()) return null
        return Result(ordered, listOf(
            "lis10book-api=/api/p/$slug",
            "media=${ordered.size}"
        ))
    }

    private fun resolvePoleknig(
        manifest: PluginPackageManifest,
        pageUrl: String,
        fetcher: (String, Map<String, String>) -> PluginHttpResponse?
    ): Result? {
        val uri = SafeUri.parse(pageUrl) ?: return null
        val bookId = Regex("^/books/(\\d+)(?:/|$)").find(uri.path.orEmpty())?.groupValues?.getOrNull(1)
            ?: return null
        val playlistUrl = "${uri.scheme}://${uri.authority}/books/$bookId/playlist.txt"
        val response = fetcher(
            playlistUrl,
            mapOf(
                "Referer" to pageUrl,
                "Accept" to "application/json,text/plain,*/*",
                "X-Requested-With" to "XMLHttpRequest"
            )
        ) ?: return null
        if (response.statusCode !in 200..299) return null
        val urls = PoleknigPlaylistPolicy.extract(response.body, response.finalUrl)
            .filter { url ->
                hostAllowed(url, manifest.permissions.effectiveDownloadHosts) &&
                    (isHttpMedia(url) || isPoleknigResolver(url))
            }
            .distinct()
        if (urls.isEmpty()) return null
        return Result(urls, listOf(
            "poleknig-playlist=/books/$bookId/playlist.txt",
            "media=${urls.size}"
        ))
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): PluginHttpResponse? = runCatching {
        HostPluginHttpTransport.getWithRedirects(url, headers, maxResponseBytes = 8L * 1024L * 1024L)
    }.getOrNull()

    private fun extractBazaPlaylistUrl(html: String, baseUrl: String): String? {
        val patterns = listOf(
            Regex("(?is)file\\s*:\\s*[\\\"']([^\\\"']+\\.pl\\.txt(?:\\?[^\\\"']*)?)[\\\"']"),
            Regex("(?is)[\\\"']file[\\\"']\\s*:\\s*[\\\"']([^\\\"']+\\.pl\\.txt(?:\\?[^\\\"']*)?)[\\\"']"),
            Regex("(?is)(https?:\\/\\/[^\\s\\\"'<>]+\\.pl\\.txt(?:\\?[^\\s\\\"'<>]*)?)")
        )
        val raw = patterns.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1) } ?: return null
        return resolveUrl(baseUrl, raw)
    }

    private fun extractKnigavuheBookId(html: String): String? {
        val patterns = listOf(
            Regex("/ajax/book_data/(\\d+)/"),
            Regex("/play/id/(\\d+)/?"),
            Regex("/covers/(\\d+)(?:[/._-]|$)"),
            Regex("/audio/(\\d+)/(?:mobile/)?"),
            Regex("(?i)data-book-id\\s*=\\s*[\\\"'](\\d+)[\\\"']"),
            Regex("(?i)[\\\"']book_id[\\\"']\\s*:\\s*[\\\"']?(\\d+)"),
            Regex("(?i)[\\\"']bookId[\\\"']\\s*:\\s*[\\\"']?(\\d+)"),
            Regex("(?i)book[_-]?id[\\\"']?\\s*[:=]\\s*[\\\"']?(\\d+)")
        )
        return patterns.firstNotNullOfOrNull { it.find(html)?.groupValues?.getOrNull(1) }
    }

    private fun extractKnigavuheMergedPlaylist(html: String): JSONArray? {
        val markers = listOf("\"merged_playlist\"", "'merged_playlist'", "merged_playlist")
        for (marker in markers) {
            val raw = extractBalancedArrayAfter(html, marker) ?: continue
            val parsed = runCatching { JSONArray(raw) }.getOrNull() ?: continue
            if (parsed.length() > 0) return parsed
        }
        return null
    }

    private fun extractBalancedObjectAfter(text: String, marker: String): String? {
        val startMarker = text.indexOf(marker)
        if (startMarker < 0) return null
        val start = text.indexOf('{', startMarker + marker.length)
        if (start < 0) return null
        return extractBalanced(text, start, '{', '}')
    }

    private fun extractBalancedArrayAfter(text: String, marker: String): String? {
        val startMarker = text.indexOf(marker)
        if (startMarker < 0) return null
        val start = text.indexOf('[', startMarker + marker.length)
        if (start < 0) return null
        return extractBalanced(text, start, '[', ']')
    }

    internal fun extractBalanced(text: String, start: Int, open: Char, close: Char): String? {
        var depth = 0
        var quote: Char? = null
        var escaped = false
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (quote != null) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == quote) quote = null
                i++
                continue
            }
            if (c == '/' && i + 1 < text.length) {
                val next = text[i + 1]
                if (next == '/') {
                    val eol = text.indexOf('\n', i + 2)
                    i = if (eol < 0) text.length else eol + 1
                    continue
                }
                if (next == '*') {
                    val end = text.indexOf("*/", i + 2)
                    i = if (end < 0) text.length else end + 2
                    continue
                }
            }
            if (c == '\"' || c == '\'' || c == '`') { quote = c; i++; continue }
            if (c == open) depth++
            if (c == close) {
                depth--
                if (depth == 0) return text.substring(start, i + 1)
            }
            i++
        }
        return null
    }

    internal fun sanitizeJsObjectLiteral(raw: String): String {
        val noComments = StringBuilder(raw.length)
        var quote: Char? = null
        var escaped = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (quote != null) {
                noComments.append(c)
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == quote) quote = null
                i++
                continue
            }
            if (c == '/' && i + 1 < raw.length) {
                val next = raw[i + 1]
                if (next == '/') {
                    val eol = raw.indexOf('\n', i + 2)
                    i = if (eol < 0) raw.length else eol
                    continue
                }
                if (next == '*') {
                    val end = raw.indexOf("*/", i + 2)
                    i = if (end < 0) raw.length else end + 2
                    continue
                }
            }
            if (c == '\"' || c == '\'') quote = c
            noComments.append(c)
            i++
        }
        return noComments.toString().replace(Regex(",\\s*([}\\]])"), "$1")
    }

    private fun extractJsonMedia(raw: String, baseUrl: String): List<String> {
        fun collect(value: Any?, out: MutableList<String>) {
            when (value) {
                is JSONArray -> for (i in 0 until value.length()) collect(value.opt(i), out)
                is JSONObject -> {
                    val preferred = listOf("src", "url", "file", "path")
                    preferred.forEach { key ->
                        val v = value.optString(key).trim()
                        if (v.isNotBlank()) resolveUrl(baseUrl, v)?.let(out::add)
                    }
                    val keys = value.keys()
                    while (keys.hasNext()) collect(value.opt(keys.next()), out)
                }
                is String -> if (value.contains(".mp3", true) || value.contains(".m4a", true) ||
                    value.contains(".m4b", true) || value.contains(".aac", true) ||
                    value.contains(".ogg", true) || value.contains(".opus", true) ||
                    value.contains(".flac", true)) {
                    resolveUrl(baseUrl, value)?.let(out::add)
                }
            }
        }
        val out = mutableListOf<String>()
        val parsed: Any = runCatching { JSONArray(raw) }.getOrElse {
            runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        }
        collect(parsed, out)
        return out
    }

    private fun firstHttpString(obj: JSONObject, vararg keys: String): String? = keys.asSequence()
        .map { obj.optString(it).trim().replace("\\/", "/") }
        .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }

    private fun resolveUrl(baseUrl: String, raw: String?): String? = SafeUri.resolve(baseUrl, raw)

    private fun isHttpMedia(url: String): Boolean {
        val uri = SafeUri.parse(url) ?: return false
        val ext = uri.path.orEmpty().substringAfterLast('.', "").lowercase()
        return uri.scheme?.lowercase() in setOf("http", "https") && ext in setOf("mp3", "m4a", "m4b", "aac", "ogg", "opus", "flac")
    }

    private fun isPoleknigResolver(url: String): Boolean {
        val uri = SafeUri.parse(url) ?: return false
        return uri.scheme?.lowercase() in setOf("http", "https") &&
            Regex("^/files/\\d+/?$").matches(uri.path.orEmpty())
    }

    private fun hostAllowed(url: String, allowed: Set<String>): Boolean {
        val host = SafeUri.parse(url)?.host?.lowercase().orEmpty()
        return allowed.any { a -> host == a.lowercase() || host.endsWith(".${a.lowercase()}") }
    }
}
