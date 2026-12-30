package org.audoiboo.tracker

import org.json.JSONObject

internal object BackupSanitizationPolicy {
    val SENSITIVE_NETWORK_KEYS = setOf("proxy_user", "proxy_pass")
    private const val PROXY_HOST_KEY = "proxy_host"
    private const val PROXY_PASS_KEY = "proxy_pass"

    fun sanitizeNetworkFallback(raw: JSONObject): JSONObject {
        val out = JSONObject()
        val keys = raw.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in SENSITIVE_NETWORK_KEYS) {
                out.put(key, raw.get(key))
            }
        }
        return out
    }

    fun mergeRestoredNetworkFallback(
        existing: Map<String, Any?>,
        incoming: JSONObject
    ): Map<String, Any?> {
        val merged = linkedMapOf<String, Any?>()
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!incoming.isNull(key)) {
                merged[key] = incoming.get(key)
            }
        }
        val existingHost = (existing[PROXY_HOST_KEY] as? String)?.trim().orEmpty()
        val incomingHost = if (incoming.isNull(PROXY_HOST_KEY)) {
            ""
        } else {
            incoming.optString(PROXY_HOST_KEY, "").trim()
        }
        if (incomingHost.isNotEmpty() && existingHost.equals(incomingHost, ignoreCase = true)) {
            SENSITIVE_NETWORK_KEYS.forEach { key ->
                if (!incoming.has(key) || incoming.isNull(key)) {
                    existing[key]?.let { merged[key] = it }
                }
            }
        }
        return merged
    }

    fun snapshotNetworkFallback(current: Map<String, Any?>): Map<String, Any?> =
        LinkedHashMap(current)

    fun prepareNetworkFallbackEntriesForStorage(
        entries: Map<String, Any?>,
        encrypt: (String) -> String
    ): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        entries.forEach { (key, value) ->
            if (value != null) {
                out[key] = if (key == PROXY_PASS_KEY && value is String) {
                    prepareProxyPasswordForStorage(value, encrypt)
                } else {
                    value
                }
            }
        }
        return out
    }

    fun prepareProxyPasswordForStorage(value: String, encrypt: (String) -> String): String {
        if (value.isBlank() || SecretEnvelopePolicy.isEncrypted(value)) return value
        return encrypt(value)
    }
}
