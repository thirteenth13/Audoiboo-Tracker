package org.audoiboo.tracker

import android.util.Log
import org.audoiboo.tracker.plugin.HostPluginHttpTransport
import org.audoiboo.tracker.plugin.SafeUri
import org.audoiboo.tracker.plugin.SeriesDiagnosticLog
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.URLDecoder

internal data class FastBook(
    val title: String,
    val url: String,
    val author: String?,
    val coverUrl: String?,
    val seriesTitle: String? = null
)
internal data class FastResolvedSeries(val name: String, val url: String)

/** Fast first-stage parser. Returning null/empty deliberately falls back to WebView. */
internal object AudiobooFastParser {
    private const val UA = "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/140 Mobile Safari/537.36"
    private const val MAX_SERIES_PAGES = 100
    private const val MAX_AUTHOR_PAGES = 30

    private data class ParsedCard(
        val book: FastBook,
        val authorUrl: String?
    )

    fun resolveSeries(url: String): FastResolvedSeries? = runCatching {
        val doc = fetch(url)
        val location = doc.location().ifBlank { url }
        val uri = SafeUri.parse(location) ?: return@runCatching null

        if (isKnigavuhe(uri.host)) {
            return@runCatching resolveKnigavuheSeries(doc, location)
        }

        if (uri.path.orEmpty().contains("/xfsearch/cikl/", true)) {
            val clean = location.replace(Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE), "/")
            val segment = uri.path.split('/').filter { it.isNotBlank() }
                .let { p -> p.indexOfFirst { it.equals("cikl", true) }.let { i -> if (i >= 0) p.getOrNull(i + 1) else null } }
            val name = segment?.let { URLDecoder.decode(it, "UTF-8").replace('+', ' ') }?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: doc.selectFirst("h1")?.text()?.trim()
            if (!name.isNullOrBlank()) FastResolvedSeries(name, clean) else null
        } else {
            val a = doc.select("a[href*=/xfsearch/cikl/]").firstOrNull { it.text().isNotBlank() }
            a?.absUrl("href")?.takeIf { it.isNotBlank() }?.let { FastResolvedSeries(a.text().trim(), it.replace(Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE), "/")) }
        }
    }.getOrNull()

    fun parseSeries(url: String): List<FastBook>? = runCatching {
        val host = SafeUri.parse(url)?.host
        if (isKnigavuhe(host)) return@runCatching parseKnigavuheSeries(url)

        val collected = linkedMapOf<String, FastBook>()
        val authorUrls = linkedSetOf<String>()
        val targetSeries = seriesNameFromUrl(url)

        crawlPages(url, MAX_SERIES_PAGES) { doc ->
            parseCards(doc).forEach { parsed ->
                collected[parsed.book.url] = parsed.book
                parsed.authorUrl?.let(authorUrls::add)
            }
        }

        // Audioboo occasionally exposes a just-published volume on the author's page before the
        // xfsearch/cikl listing catches up. It also sometimes flattens older subseries volumes into
        // their parent series metadata. Recover both cases from the same author: exact declared
        // series matches are accepted, and a flattened card is accepted only when its title itself
        // structurally starts with the requested subseries followed by a volume number.
        if (!targetSeries.isNullOrBlank()) {
            authorUrls.forEach { authorUrl ->
                crawlPages(authorUrl, MAX_AUTHOR_PAGES) { doc ->
                    parseCards(doc).forEach { parsed ->
                        if (belongsToTargetSeries(targetSeries, parsed.book)) {
                            collected.putIfAbsent(parsed.book.url, parsed.book)
                        }
                    }
                }
            }
        }

        collected.values.toList().takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun findArchive(url: String): String? = runCatching {
        val doc = fetch(url)
        doc.select(".black_button_olako a[href*=/engine/go.php?url=], a[href*=/engine/go.php?url=]")
            .firstOrNull { a ->
                val text = a.text().lowercase()
                !text.contains("торрент") && !a.attr("href").startsWith("magnet:")
            }?.let { it.absUrl("href").ifBlank { it.attr("href") } }?.takeIf { it.startsWith("http") }
    }.getOrNull()

    private fun resolveKnigavuheSeries(doc: Document, location: String): FastResolvedSeries? {
        val uri = SafeUri.parse(location) ?: return null
        if (uri.path.orEmpty().contains("/series/", true)) {
            val h1 = doc.selectFirst("h1")?.text()?.trim().orEmpty()
            val fromHeading = Regex("(?iu)^цикл\\s*[«\"“]?(.+?)[»\"”]?\\s+автор(?![\\p{L}\\p{N}_])")
                .find(h1)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            val fromSlug = uri.path.split('/').filter { it.isNotBlank() }
                .let { parts -> parts.indexOfFirst { it.equals("series", true) }.let { i -> parts.getOrNull(i + 1) } }
                ?.let { URLDecoder.decode(it, "UTF-8").replace('-', ' ').replace('+', ' ').trim() }
                ?.takeIf { it.isNotBlank() }
            val name = fromHeading ?: fromSlug ?: return null
            return FastResolvedSeries(name, location)
        }

        val link = doc.select("a[href*=/series/]")
            .firstOrNull { it.text().trim().isNotBlank() }
            ?: return null
        val href = link.absUrl("href").ifBlank { link.attr("href") }
        val name = link.text().trim().removePrefix("Цикл").trim(' ', '«', '»', '"', '“', '”')
        return if (href.isNotBlank() && name.isNotBlank()) FastResolvedSeries(name, href) else null
    }

    private fun parseKnigavuheSeries(url: String): List<FastBook>? {
        val doc = fetch(url)
        val resolved = resolveKnigavuheSeries(doc, doc.location().ifBlank { url })
        val seriesName = resolved?.name
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: return null
        val author = doc.selectFirst("a[href*=/author/]")?.text()?.trim()?.takeIf { it.isNotBlank() }

        return doc.select("a[href*=/book/]")
            .mapNotNull { a ->
                val href = a.absUrl("href").ifBlank { a.attr("href") }
                val uri = SafeUri.parse(href) ?: return@mapNotNull null
                if (!isKnigavuhe(uri.host) || !uri.path.orEmpty().contains("/book/", true)) return@mapNotNull null
                val title = a.text().trim()
                    .replace(Regex("^\\d+\\.\\s*"), "")
                    .takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                FastBook(title = title, url = href, author = author, coverUrl = null, seriesTitle = seriesName)
            }
            .distinctBy { it.url }
            .takeIf { it.isNotEmpty() }
    }

    private fun isKnigavuhe(host: String?): Boolean {
        val normalized = host?.lowercase()?.trimEnd('.') ?: return false
        return normalized == "knigavuhe.org" || normalized.endsWith(".knigavuhe.org")
    }

    private fun crawlPages(startUrl: String, maxPages: Int, consume: (Document) -> Unit) {
        val visited = mutableSetOf<String>()
        var next: String? = startUrl
        var pages = 0
        while (!next.isNullOrBlank() && visited.add(next) && pages++ < maxPages) {
            val doc = fetch(next)
            consume(doc)
            next = nextPage(doc)
        }
    }

    private fun parseCards(doc: Document): List<ParsedCard> = doc.select("article.card").mapNotNull { card ->
        val a = card.selectFirst("h2.card__title a[href]") ?: return@mapNotNull null
        val href = a.absUrl("href").ifBlank { a.attr("href") }
        val title = a.text().trim()
        if (href.isBlank() || title.isBlank()) return@mapNotNull null

        val authorLi = card.select("li").firstOrNull { it.text().trim().startsWith("Автор:", true) }
        val authorAnchor = authorLi?.selectFirst("a[href]")
        val author = authorAnchor?.text()?.trim().takeUnless { it.isNullOrBlank() }
            ?: authorLi?.text()?.replace(Regex("(?iu)^Автор:\\s*"), "")?.trim()
        val authorUrl = authorAnchor?.absUrl("href")?.takeIf { it.isNotBlank() }

        val seriesLi = card.select("li").firstOrNull {
            it.text().trim().startsWith("Серия:", true) || it.text().trim().startsWith("Серия ", true)
        }
        val seriesTitle = seriesLi?.selectFirst("a[href*=/xfsearch/cikl/]")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: seriesLi?.text()
                ?.replace(Regex("(?iu)^Серия:?\\s*"), "")
                ?.replace(Regex("\\s*\\(\\d+\\)\\s*$"), "")
                ?.trim()
                ?.takeIf { it.isNotBlank() }

        val img = card.selectFirst("img")
        val cover = img?.let { it.absUrl(if (it.hasAttr("data-src")) "data-src" else "src") }?.takeIf { it.isNotBlank() }

        ParsedCard(
            book = FastBook(title, href, author, cover, seriesTitle),
            authorUrl = authorUrl
        )
    }

    internal fun nextPage(doc: Document): String? {
        val location = doc.location()
        val current = Regex("/page/(\\d+)/?", RegexOption.IGNORE_CASE).find(location)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 1
        val basePath = SafeUri.parse(location)?.path?.replace(Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE), "/") ?: return null
        return doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val u = SafeUri.parse(href) ?: return@mapNotNull null
            val path = u.path.orEmpty()
            val m = Regex("/page/(\\d+)/?", RegexOption.IGNORE_CASE).find(path) ?: return@mapNotNull null
            val page = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val sameBase = path.replace(Regex("/page/\\d+/?$", RegexOption.IGNORE_CASE), "/") == basePath
            if (sameBase && page > current) page to href else null
        }.minByOrNull { it.first }?.second
    }

    private fun seriesNameFromUrl(url: String): String? = runCatching {
        val path = SafeUri.parse(url)?.path.orEmpty().split('/').filter { it.isNotBlank() }
        val index = path.indexOfFirst { it.equals("cikl", true) }
        path.getOrNull(index + 1)
            ?.let { URLDecoder.decode(it, "UTF-8").replace('+', ' ') }
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun belongsToTargetSeries(targetSeries: String, book: FastBook): Boolean {
        val declared = book.seriesTitle
        if (!declared.isNullOrBlank() && sameSeries(targetSeries, declared)) return true

        val target = normalizeSeries(targetSeries)
        val title = normalizeSeries(book.title)
        val start = title.indexOf(target)
        if (target.isBlank() || start < 0) return false
        val suffix = title.substring(start + target.length).trim()
        val firstToken = suffix.substringBefore(' ').trim()
        return firstToken.matches(Regex("^\\d+(?:[.-]\\d+)*$"))
    }

    private fun sameSeries(left: String, right: String): Boolean = normalizeSeries(left) == normalizeSeries(right)

    private fun normalizeSeries(value: String): String = value
        .lowercase()
        .replace('ё', 'е')
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    private fun fetch(url: String): Document = try {
        val referrer = SafeUri.parse(url)?.let { uri ->
            if (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) "${uri.scheme}://${uri.host}/" else null
        } ?: "https://audioboo.org/"
        val response = HostPluginHttpTransport.getWithRedirects(
            url = url,
            headers = mapOf(
                "User-Agent" to UA,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                "Accept-Language" to "ru-RU,ru;q=0.9,uk-UA;q=0.8,uk;q=0.7,en-US;q=0.6,en;q=0.5",
                "Cache-Control" to "no-cache",
                "Pragma" to "no-cache",
                "Upgrade-Insecure-Requests" to "1",
                "Sec-Fetch-Dest" to "document",
                "Sec-Fetch-Mode" to "navigate",
                "Sec-Fetch-Site" to "same-origin",
                "Sec-Fetch-User" to "?1",
                "Referer" to referrer
            )
        )

        val body = response.body
        val netMessage = "NET audioboo GET $url -> ${response.statusCode}, ${body.length}b final=${response.finalUrl}"
        Log.d("AudoibooNet", netMessage)
        Log.i("AudoibooSeries", netMessage)
        SeriesDiagnosticLog.i(netMessage)
        if (response.statusCode !in 200..299) {
            throw IOException("HTTP ${response.statusCode} fetching $url")
        }
        Jsoup.parse(body, response.finalUrl)
    } catch (t: Throwable) {
        val netMessage = "NET audioboo GET $url FAILED"
        Log.e("AudoibooNet", netMessage, t)
        Log.e("AudoibooSeries", netMessage, t)
        SeriesDiagnosticLog.e(netMessage, t)
        throw t
    }
}
