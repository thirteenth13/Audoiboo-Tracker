package org.audoiboo.tracker

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BackupSanitizationPolicyTest {
    @Test fun stripsProxyCredentialsFromExportedNetworkFallback() {
        val raw = JSONObject()
            .put("proxy_enabled", true)
            .put("proxy_type", "SOCKS5")
            .put("proxy_host", "proxy.example")
            .put("proxy_port", 1080)
            .put("proxy_user", "alice")
            .put("proxy_pass", "s3cr3t")

        val sanitized = BackupSanitizationPolicy.sanitizeNetworkFallback(raw)

        assertEquals(true, sanitized.getBoolean("proxy_enabled"))
        assertEquals("SOCKS5", sanitized.getString("proxy_type"))
        assertEquals("proxy.example", sanitized.getString("proxy_host"))
        assertEquals(1080, sanitized.getInt("proxy_port"))
        assertFalse(sanitized.has("proxy_user"))
        assertFalse(sanitized.has("proxy_pass"))
    }

    @Test fun preservesLocalProxyCredentialsWhenSanitizedBackupIsRestoredForSameHost() {
        val existing = mapOf(
            "proxy_enabled" to true,
            "proxy_host" to "proxy.example",
            "proxy_port" to 1080,
            "proxy_user" to "alice",
            "proxy_pass" to "enc:v1:local"
        )
        val incoming = JSONObject()
            .put("proxy_enabled", true)
            .put("proxy_host", "proxy.example")
            .put("proxy_port", 1080)

        val merged = BackupSanitizationPolicy.mergeRestoredNetworkFallback(existing, incoming)
        assertEquals("alice", merged["proxy_user"])
        assertEquals("enc:v1:local", merged["proxy_pass"])
    }

    @Test fun dropsLocalProxyCredentialsWhenRestoredBackupSwitchesProxyHost() {
        val existing = mapOf(
            "proxy_host" to "old.example",
            "proxy_user" to "alice",
            "proxy_pass" to "enc:v1:local"
        )
        val incoming = JSONObject().put("proxy_host", "new.example").put("proxy_port", 8080)

        val merged = BackupSanitizationPolicy.mergeRestoredNetworkFallback(existing, incoming)
        assertFalse(merged.containsKey("proxy_user"))
        assertFalse(merged.containsKey("proxy_pass"))
    }

    @Test fun preservesLocalProxyCredentialsCaseInsensitivelyForSameHost() {
        val existing = mapOf(
            "proxy_host" to "Proxy.Example",
            "proxy_user" to "alice",
            "proxy_pass" to "enc:v1:local"
        )
        val incoming = JSONObject()
            .put("proxy_host", "  proxy.example  ")
            .put("proxy_port", 1080)

        val merged = BackupSanitizationPolicy.mergeRestoredNetworkFallback(existing, incoming)
        assertEquals("alice", merged["proxy_user"])
        assertEquals("enc:v1:local", merged["proxy_pass"])
    }

    @Test fun dropsLocalProxyCredentialsWhenIncomingProxyHostIsBlank() {
        val existing = mapOf(
            "proxy_host" to "",
            "proxy_user" to "alice",
            "proxy_pass" to "enc:v1:local"
        )
        val incoming = JSONObject().put("proxy_host", "   ")

        val merged = BackupSanitizationPolicy.mergeRestoredNetworkFallback(existing, incoming)
        assertFalse(merged.containsKey("proxy_user"))
        assertFalse(merged.containsKey("proxy_pass"))
    }

    @Test fun keepsLegacyBackupCredentialsInsteadOfOverwritingWithLocalValues() {
        val existing = mapOf(
            "proxy_host" to "proxy.example",
            "proxy_user" to "local-user",
            "proxy_pass" to "enc:v1:local"
        )
        val incoming = JSONObject()
            .put("proxy_host", "proxy.example")
            .put("proxy_user", "legacy-user")
            .put("proxy_pass", "legacy-plain-secret")

        val merged = BackupSanitizationPolicy.mergeRestoredNetworkFallback(existing, incoming)
        assertEquals("legacy-user", merged["proxy_user"])
        assertEquals("legacy-plain-secret", merged["proxy_pass"])
    }

    @Test fun preparesProxyPasswordForStorageByEncryptingOnlyNonBlankPlaintext() {
        var encryptCalls = 0
        val fakeEncrypt: (String) -> String = { plain ->
            encryptCalls += 1
            "enc:v1:fake:$plain"
        }

        assertEquals(
            "enc:v1:fake:legacy-secret",
            BackupSanitizationPolicy.prepareProxyPasswordForStorage("legacy-secret", fakeEncrypt)
        )
        assertEquals(1, encryptCalls)

        assertEquals(
            "enc:v1:already:encrypted",
            BackupSanitizationPolicy.prepareProxyPasswordForStorage("enc:v1:already:encrypted", fakeEncrypt)
        )
        assertEquals("", BackupSanitizationPolicy.prepareProxyPasswordForStorage("", fakeEncrypt))
        assertEquals("   ", BackupSanitizationPolicy.prepareProxyPasswordForStorage("   ", fakeEncrypt))
        assertEquals(1, encryptCalls)
    }
}
