package org.audoiboo.tracker

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import okhttp3.Request
import org.audoiboo.tracker.plugin.NetworkProxyConfig
import org.audoiboo.tracker.plugin.NetworkProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadNetworkFallbackPolicyTest {
    private val usableProxy = NetworkProxyConfig(enabled = true, type = NetworkProxyType.HTTP, host = "proxy.example", port = 8080, username = "u", password = "p")
    private val disabledProxy = NetworkProxyConfig(enabled = false, host = "proxy.example", port = 8080)

    @Test fun retriesViaUsableProxyOnNetworkRouteOrDnsErrors() {
        assertTrue(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(UnknownHostException("dns"), usableProxy))
        assertTrue(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(ConnectException("refused"), usableProxy))
        assertTrue(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(SocketTimeoutException("timeout"), usableProxy))
        assertTrue(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(NoRouteToHostException("no route"), usableProxy))
        assertTrue(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(SocketException("reset"), usableProxy))
        assertTrue(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(IOException("wrapped", UnknownHostException("dns")), usableProxy))
    }

    @Test fun doesNotRetryWhenProxyIsDisabledOrErrorIsNonNetwork() {
        assertFalse(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(UnknownHostException("dns"), disabledProxy))
        assertFalse(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(IllegalStateException("HTTP 404"), usableProxy))
        assertFalse(DownloadNetworkFallbackPolicy.shouldRetryViaProxy(IOException("disk full"), usableProxy))
    }

    @Test fun sendsProxyAuthHeaderAtMostOnceToPrevent407Loops() {
        assertTrue(DownloadNetworkFallbackPolicy.shouldSendProxyAuth(existingProxyAuthHeader = null, proxy = usableProxy))
        assertFalse(DownloadNetworkFallbackPolicy.shouldSendProxyAuth(existingProxyAuthHeader = "Basic dTpw", proxy = usableProxy))
        assertFalse(DownloadNetworkFallbackPolicy.shouldSendProxyAuth(existingProxyAuthHeader = null, proxy = usableProxy.copy(type = NetworkProxyType.SOCKS5)))
        assertFalse(DownloadNetworkFallbackPolicy.shouldSendProxyAuth(existingProxyAuthHeader = null, proxy = usableProxy.copy(username = "")))
        assertFalse(DownloadNetworkFallbackPolicy.shouldSendProxyAuth(existingProxyAuthHeader = null, proxy = disabledProxy.copy(username = "u", password = "p")))
    }

    @Test fun sanitizeRefererPreservesStandardAsciiHttpAndHttpsUrls() {
        assertEquals(
            "https://example.com/books/123?part=1",
            DownloadNetworkFallbackPolicy.sanitizeReferer("https://example.com/books/123?part=1")
        )
        assertEquals(
            "http://example.com/catalog/item",
            DownloadNetworkFallbackPolicy.sanitizeReferer("  http://example.com/catalog/item  ")
        )
    }

    @Test fun sanitizeRefererEncodesCyrillicAndNonAsciiUrlsForOkHttpHeader() {
        val sanitized = DownloadNetworkFallbackPolicy.sanitizeReferer(
            "https://книга.example.com/аудіо/Книга 1?назва=Привіт"
        )
        assertNotNull(sanitized)
        val asciiValue = sanitized!!
        assertTrue("Expected pure ASCII referer, got: $asciiValue", asciiValue.all { it.code in 0x20..0x7E })
        assertTrue("Expected punycoded host in: $asciiValue", asciiValue.startsWith("https://xn--"))
        assertTrue("Expected percent-encoded path in: $asciiValue", asciiValue.contains("%D0%"))

        val request = Request.Builder()
            .url("https://example.com/archive.zip")
            .header("Referer", asciiValue)
            .build()
        assertEquals(asciiValue, request.header("Referer"))
    }

    @Test fun sanitizeRefererReturnsNullForNonHttpSchemesAndBlankStrings() {
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer(""))
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("   "))
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("catalog://book/123"))
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("ftp://example.com/file.zip"))
    }

    @Test fun sanitizeRefererReturnsNullForMalformedAndControlCharStrings() {
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("https://example.com/\r\nfoo"))
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("https://example.com/\u0000foo"))
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("not a url"))
        assertNull(DownloadNetworkFallbackPolicy.sanitizeReferer("https://"))
    }

    @Test fun sanitizeRefererStripsUnicodeFragmentsAndUserinfoForOkHttpHeader() {
        val sanitized = DownloadNetworkFallbackPolicy.sanitizeReferer(
            "https://user:secret@example.com/books/123?part=1#привіт"
        )
        assertEquals("https://example.com/books/123?part=1", sanitized)
        val request = Request.Builder()
            .url("https://example.com/archive.zip")
            .header("Referer", sanitized!!)
            .build()
        assertEquals("https://example.com/books/123?part=1", request.header("Referer"))
    }
}
