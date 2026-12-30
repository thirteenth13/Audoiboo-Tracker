package org.audoiboo.tracker

import org.json.JSONArray
import org.json.JSONObject

/** Pure migration and backup serialization rules for moving PlayerLibrary out of SharedPreferences JSON. */
internal object PlayerLibraryMigrationPolicy {
    fun parseLegacyJson(raw: String?): List<PlayerLibraryItem> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val byUri = LinkedHashMap<String, PlayerLibraryItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uri = o.optRawString("uri").trim()
            if (uri.isBlank()) continue
            byUri[uri] = PlayerLibraryItem(
                uri = uri,
                name = o.optRawString("name"),
                relativePath = o.optRawString("relativePath"),
                bookTitle = o.optNullableString("bookTitle"),
                series = o.optNullableString("series"),
                author = o.optNullableString("author")
            )
        }
        return byUri.values.toList()
    }

    fun shouldClearLegacyPrefs(roomCount: Int, parsedCount: Int, rawWasPresent: Boolean): Boolean =
        rawWasPresent && (roomCount > 0 || parsedCount > 0)

    fun isValidBackupPayload(obj: JSONObject): Boolean {
        if (!obj.has("items") || obj.isNull("items")) return true
        val raw = obj.opt("items") as? String ?: return false
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return false
        for (i in 0 until arr.length()) {
            if (arr.optJSONObject(i) == null) return false
        }
        return true
    }

    fun toBackupJson(items: List<PlayerLibraryItem>): JSONObject {
        val arr = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
                .put("uri", item.uri)
                .put("name", item.name)
                .put("relativePath", item.relativePath)
            if (item.bookTitle != null) obj.put("bookTitle", item.bookTitle)
            if (item.series != null) obj.put("series", item.series)
            if (item.author != null) obj.put("author", item.author)
            arr.put(obj)
        }
        return JSONObject().put("items", arr.toString())
    }

    private fun JSONObject.optRawString(key: String): String =
        if (!has(key) || isNull(key)) "" else optString(key)

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() && it != "null" }
    }
}
