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

    @Test fun snapshotPreservesLocalCredentialsAcrossFailedHostSwitchRollback() {
        val prefs = linkedMapOf<String, Any?>(
            "proxy_enabled" to true,
            "proxy_type" to "SOCKS5",
            "proxy_host" to "old.example",
            "proxy_port" to 1080,
            "proxy_user" to "alice",
            "proxy_pass" to "enc:v1:local"
        )
        val snapshot = BackupSanitizationPolicy.snapshotNetworkFallback(prefs)
        val rollbackSanitized = BackupSanitizationPolicy.sanitizeNetworkFallback(JSONObject(prefs))
        assertFalse(rollbackSanitized.has("proxy_user"))
        assertFalse(rollbackSanitized.has("proxy_pass"))

        val incomingSwitchHost = JSONObject()
            .put("proxy_enabled", true)
            .put("proxy_host", "new.example")
            .put("proxy_port", 8080)
        val afterFailedApply = BackupSanitizationPolicy.mergeRestoredNetworkFallback(prefs, incomingSwitchHost)
        prefs.clear()
        prefs.putAll(afterFailedApply)
        assertFalse(prefs.containsKey("proxy_user"))
        assertFalse(prefs.containsKey("proxy_pass"))

        // Applying sanitized rollback JSON alone cannot recover credentials because host switched.
        val sanitizedRollbackOnly = BackupSanitizationPolicy.mergeRestoredNetworkFallback(prefs, rollbackSanitized)
        assertEquals("old.example", sanitizedRollbackOnly["proxy_host"])
        assertFalse(sanitizedRollbackOnly.containsKey("proxy_user"))
        assertFalse(sanitizedRollbackOnly.containsKey("proxy_pass"))

        // Restoring the in-memory snapshot recovers all fields and encrypted password without re-encrypting.
        var encryptCalls = 0
        val restoredFromSnapshot = BackupSanitizationPolicy.prepareNetworkFallbackEntriesForStorage(snapshot) {
            encryptCalls += 1
            "enc:v1:unexpected:$it"
        }
        assertEquals(true, restoredFromSnapshot["proxy_enabled"])
        assertEquals("SOCKS5", restoredFromSnapshot["proxy_type"])
        assertEquals("old.example", restoredFromSnapshot["proxy_host"])
        assertEquals(1080, restoredFromSnapshot["proxy_port"])
        assertEquals("alice", restoredFromSnapshot["proxy_user"])
        assertEquals("enc:v1:local", restoredFromSnapshot["proxy_pass"])
        assertEquals(0, encryptCalls)
    }

    @Test fun prepareNetworkFallbackEntriesEncryptsLegacyPlaintextAndDropsNulls() {
        val entries = mapOf<String, Any?>(
            "proxy_host" to "proxy.example",
            "proxy_port" to 1080,
            "proxy_user" to "alice",
            "proxy_pass" to "plain-secret",
            "stale_null" to null
        )

        val prepared = BackupSanitizationPolicy.prepareNetworkFallbackEntriesForStorage(entries) { "enc:v1:$it" }

        assertEquals("proxy.example", prepared["proxy_host"])
        assertEquals(1080, prepared["proxy_port"])
        assertEquals("alice", prepared["proxy_user"])
        assertEquals("enc:v1:plain-secret", prepared["proxy_pass"])
        assertFalse(prepared.containsKey("stale_null"))
    }
}
