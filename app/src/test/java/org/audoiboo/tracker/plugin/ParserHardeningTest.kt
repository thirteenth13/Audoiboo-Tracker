package org.audoiboo.tracker.plugin

import org.audoiboo.tracker.AudiobooFastParser
import org.audoiboo.tracker.ebook.EbookImportException
import org.audoiboo.tracker.ebook.Fb2Importer
import org.audoiboo.tracker.plugin.flibusta.FlibustaSiteParser
import org.audoiboo.tracker.plugin.flibusta.extractWaitSeconds
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets

class ParserHardeningTest {
    @Test
    fun safeUriParsesAndResolvesUnencodedCyrillicAndSpaces() {
        val parsed = SafeUri.parse("https://audioboo.org/xfsearch/cikl/Звездная кровь/")
        assertNotNull(parsed)
        assertEquals("audioboo.org", parsed?.host)

        val resolved = SafeUri.resolve(
            "https://audioboo.org/xfsearch/cikl/Звездная кровь/",
            "/xfsearch/cikl/Звездная кровь/page/2/"
        )
        assertNotNull(resolved)
        assertTrue(resolved!!.startsWith("https://audioboo.org/xfsearch/cikl/"))
        assertTrue(resolved.endsWith("/page/2/"))
    }

    @Test
    fun followRedirectsHandlesCrossProtocolAndStripsCredentialsCrossHost() {
        val seenHeaders = mutableListOf<Pair<String, Map<String, String>>>()
        val final = HostPluginHttpTransport.followRedirects(
            startUrl = "http://flibusta.site/b/1/fb2",
            headers = mapOf("Cookie" to "sid=1", "Authorization" to "Bearer tok", "Accept" to "*/*"),
            maxRedirects = 4,
            fetch = { url, headers ->
                seenHeaders += url to headers
                when (url) {
                    "http://flibusta.site/b/1/fb2" -> PluginHttpResponse(
                        statusCode = 301,
                        finalUrl = url,
                        body = "",
                        headers = mapOf("Location" to listOf("https://cdn.flibusta.one/files/1.fb2.zip"))
                    )
                    else -> PluginHttpResponse(200, url, "OK", emptyMap())
                }
            },
            statusOf = { it.statusCode },
            finalUrlOf = { it.finalUrl },
            headersOf = { it.headers }
        )

        assertEquals(200, final.statusCode)
        assertEquals("https://cdn.flibusta.one/files/1.fb2.zip", final.finalUrl)
        assertEquals(2, seenHeaders.size)
        val secondHeaders = seenHeaders[1].second
        assertFalse(secondHeaders.containsKey("Cookie"))
        assertFalse(secondHeaders.containsKey("Authorization"))
        assertEquals("*/*", secondHeaders["Accept"])
    }

    @Test
    fun slugifyRussianHandlesUkrainianLettersIntoPureAscii() {
        val runtime = DeclarativePluginRuntime(PluginSandbox(PluginHttpTransport { req, _ ->
            PluginHttpResponse(200, req.url, "")
        }))
        val slug = runtime.slugifyRussian("Їжак і Єнот у Ґаю")
        assertEquals("yizhak-i-yenot-u-gayu", slug)
        assertTrue(slug.all { it in 'a'..'z' || it in '0'..'9' || it == '-' })
    }

    @Test
    fun declarativePluginSupportsWwwAndUnencodedUrls() {
        val manifest = PluginPackageManifest(
            id = "poleknig",
            name = "Poleknig",
            version = 8,
            apiVersion = SOURCE_PLUGIN_API_VERSION,
            hosts = setOf("poleknig.com"),
            capabilities = setOf(SourceCapability.SERIES_LOOKUP),
            permissions = PluginPermissions(networkHosts = setOf("poleknig.com"))
        )
        val plugin = DeclarativeSourcePlugin(
            manifest = manifest,
            packageDir = File("."),
            runtime = DeclarativePluginRuntime(PluginSandbox(PluginHttpTransport { req, _ ->
                PluginHttpResponse(200, req.url, "")
            }))
        )
        assertTrue(plugin.supports("https://www.poleknig.com/series/Цикл тест/"))
        assertFalse(plugin.supports("https://evilpoleknig.com/books/1"))
    }

    @Test
    fun directSiteMediaResolverSupportsPoleknigAndFiltersForeignHosts() {
        val manifest = PluginPackageManifest(
            id = "poleknig",
            name = "Poleknig",
            version = 8,
            apiVersion = SOURCE_PLUGIN_API_VERSION,
            hosts = setOf("poleknig.com"),
            capabilities = setOf(SourceCapability.DOWNLOAD_RESOLUTION),
            permissions = PluginPermissions(
                networkHosts = setOf("poleknig.com"),
                downloadHosts = setOf("poleknig.com")
            )
        )
        val result = DirectSiteMediaResolver.resolveWithFetcher(
            manifest = manifest,
            pageUrl = "https://poleknig.com/books/212841",
            fetcher = { url, _ ->
                assertEquals("https://poleknig.com/books/212841/playlist.txt", url)
                PluginHttpResponse(
                    statusCode = 200,
                    finalUrl = url,
                    body = """[
                        {"title":"01","file":"/files/10001"},
                        {"title":"02","file":"https://poleknig.com/files/10002"},
                        {"title":"bad","file":"https://evil.example/files/99999"}
                    ]""".trimIndent()
                )
            }
        )
        assertNotNull(result)
        assertEquals(
            listOf("https://poleknig.com/files/10001", "https://poleknig.com/files/10002"),
            result!!.mediaUrls
        )
    }

    @Test
    fun directSiteMediaResolverHandlesIzibJsCommentsAndTrailingCommas() {
        val manifest = PluginPackageManifest(
            id = "izib",
            name = "Izib",
            version = 8,
            apiVersion = SOURCE_PLUGIN_API_VERSION,
            hosts = setOf("izib.uk"),
            capabilities = setOf(SourceCapability.DOWNLOAD_RESOLUTION),
            permissions = PluginPermissions(
                networkHosts = setOf("izib.uk", "abookfiles.online"),
                downloadHosts = setOf("izib.uk", "abookfiles.online")
            )
        )
        val html = """
            <script>
            new XSPlayer({
                // leading comment with brace }
                "mp3_url_prefix": "https://cdn.abookfiles.online/book1",
                /* block comment */
                "tracks": [
                    ["01", "00:10", 10, "t1", "01.mp3"],
                ],
            });
            </script>
        """.trimIndent()

        val result = DirectSiteMediaResolver.resolveWithFetcher(
            manifest = manifest,
            pageUrl = "https://izib.uk/art123",
            fetcher = { url, _ -> PluginHttpResponse(200, url, html) }
        )
        assertNotNull(result)
        assertEquals(listOf("https://cdn.abookfiles.online/book1/01.mp3"), result!!.mediaUrls)
    }

    @Test
    fun portedRuntimeUsesManifestDownloadHostsInsteadOfHardcodedList() {
        val manifest = PluginPackageManifest(
            id = "custom-source",
            name = "Custom",
            version = 1,
            apiVersion = SOURCE_PLUGIN_API_VERSION,
            hosts = setOf("books.example"),
            capabilities = setOf(SourceCapability.DOWNLOAD_RESOLUTION),
            permissions = PluginPermissions(
                networkHosts = setOf("books.example"),
                downloadHosts = setOf("cdn.custom.example")
            )
        )
        assertTrue(PortedExperimentalMediaRuntime.trustedExternalMedia(manifest, "https://s1.cdn.custom.example/01.mp3"))
        assertFalse(PortedExperimentalMediaRuntime.trustedExternalMedia(manifest, "http://s1.cdn.custom.example/01.mp3"))
        assertFalse(PortedExperimentalMediaRuntime.trustedExternalMedia(manifest, "https://other.example/01.mp3"))
    }

    @Test
    fun flibustaIgnoresCommentsForWaitAndSeriesNumberAndSupportsUppercaseCyrillic() {
        val html = """
            <html><body>
              <div id="main">
                <h1>Книга — ФЛИБУСТА</h1>
                <a href="/s/10">Звездная Кровь</a>
                <p>Звездная Кровь КНИГА 3</p>
                <p>ВРЕМЯ ОЖИДАНИЯ: 15 СЕК</p>
                <div id="comments">
                  <p>Звездная Кровь книга 99, время ожидания: 90 сек</p>
                </div>
              </div>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://flibusta.site/b/100")
        assertEquals(15, extractWaitSeconds(doc))

        val page = FlibustaSiteParser.parseBookPage(html, "https://flibusta.site/b/100")
        assertEquals("Книга", page.title)
        assertEquals(3, page.seriesNumber)
    }

    @Test
    fun fb2ImporterRejectsUtf16Doctype() {
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE FictionBook [<!ENTITY x \"y\">]><FictionBook/>"
        for (charset in listOf(StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            val bytes = xml.toByteArray(charset)
            try {
                Fb2Importer.import(bytes)
                fail("Expected EbookImportException for $charset")
            } catch (e: EbookImportException) {
                assertTrue(e.message.orEmpty().contains("DOCTYPE", ignoreCase = true))
            }
        }
    }

    @Test
    fun directSiteMediaResolverAcceptsIzibAudioknigiXyzCdn() {
        val manifest = PluginPackageManifest(
            id = "izib",
            name = "Izib",
            version = 8,
            apiVersion = SOURCE_PLUGIN_API_VERSION,
            hosts = setOf("pda.izib.uk", "izib.uk"),
            capabilities = setOf(SourceCapability.DOWNLOAD_RESOLUTION),
            permissions = PluginPermissions(
                networkHosts = setOf("pda.izib.uk", "izib.uk", "abookfiles.online", "audioknigi.xyz"),
                downloadHosts = setOf("pda.izib.uk", "izib.uk", "abookfiles.online", "audioknigi.xyz")
            )
        )
        val html = """
            <script>
            new XSPlayer({
                "mp3_url_prefix": "r5.audioknigi.xyz\/aeae45377c236907\/audio",
                "tracks": [["01", "00:10", 10, "t1", "01.mp3"]]
            });
            </script>
        """.trimIndent()
        val result = DirectSiteMediaResolver.resolveWithFetcher(
            manifest = manifest,
            pageUrl = "https://pda.izib.uk/art147479",
            fetcher = { url, _ -> PluginHttpResponse(200, url, html) }
        )
        assertNotNull(result)
        assertEquals(listOf("https://r5.audioknigi.xyz/aeae45377c236907/audio/01.mp3"), result!!.mediaUrls)
    }

    @Test
    fun audiobooFastParserNextPageHandlesUnencodedCyrillicLocation() {
        val html = """
            <html><body>
              <a href="/xfsearch/cikl/Звездная кровь/page/2/">2</a>
              <a href="/xfsearch/cikl/Звездная кровь/page/3/">3</a>
            </body></html>
        """.trimIndent()
        val doc = Jsoup.parse(html, "https://audioboo.org/xfsearch/cikl/Звездная кровь/")
        val next = AudiobooFastParser.nextPage(doc)
        assertNotNull(next)
        assertTrue(next!!.contains("/page/2/"))
    }
}
