package org.audoiboo.tracker

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.audoiboo.tracker.plugin.NetworkProxyConfig
import org.audoiboo.tracker.plugin.NetworkProxyType
import org.junit.Assert.assertFalse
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
}
