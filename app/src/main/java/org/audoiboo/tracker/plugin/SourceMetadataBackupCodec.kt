package org.audoiboo.tracker.plugin

import org.json.JSONArray
import org.json.JSONObject

data class SourceMetadataSnapshot(
    val seriesSources: List<SeriesSourceEntity> = emptyList(),
    val bookSources: List<BookSourceEntity> = emptyList(),
    val seriesMatchDecisions: List<SeriesMatchDecisionEntity> = emptyList(),
    val bookMatchDecisions: List<BookMatchDecisionEntity> = emptyList()
)

object SourceMetadataBackupCodec {
    fun encode(snapshot: SourceMetadataSnapshot): JSONObject = JSONObject()
        .put("seriesSources", JSONArray().apply { snapshot.seriesSources.forEach { put(encodeSeriesSource(it)) } })
        .put("bookSources", JSONArray().apply { snapshot.bookSources.forEach { put(encodeBookSource(it)) } })
        .put("seriesMatchDecisions", JSONArray().apply { snapshot.seriesMatchDecisions.forEach { put(encodeSeriesMatchDecision(it)) } })
        .put("bookMatchDecisions", JSONArray().apply { snapshot.bookMatchDecisions.forEach { put(encodeBookMatchDecision(it)) } })

    fun decode(obj: JSONObject): SourceMetadataSnapshot? {
        val seriesSources = decodeArray(obj, "seriesSources", ::decodeSeriesSource) ?: return null
        val bookSources = decodeArray(obj, "bookSources", ::decodeBookSource) ?: return null
        val seriesMatchDecisions = decodeArray(obj, "seriesMatchDecisions", ::decodeSeriesMatchDecision) ?: return null
        val bookMatchDecisions = decodeArray(obj, "bookMatchDecisions", ::decodeBookMatchDecision) ?: return null
        return SourceMetadataSnapshot(
            seriesSources = seriesSources,
            bookSources = bookSources,
            seriesMatchDecisions = seriesMatchDecisions,
            bookMatchDecisions = bookMatchDecisions
        )
    }

    private fun encodeSeriesSource(entity: SeriesSourceEntity): JSONObject = JSONObject().apply {
        put("canonicalSeriesId", entity.canonicalSeriesId)
        put("sourceId", entity.sourceId)
        put("remoteKey", entity.remoteKey)
        put("url", entity.url)
        entity.remoteTitle?.let { put("remoteTitle", it) }
        put("relationship", entity.relationship)
        if (entity.confidence.isFinite()) put("confidence", entity.confidence.toDouble())
        put("userVerified", entity.userVerified)
        put("firstSeenAt", entity.firstSeenAt)
        put("lastSeenAt", entity.lastSeenAt)
        entity.lastCheckedAt?.let { put("lastCheckedAt", it) }
    }

    private fun encodeBookSource(entity: BookSourceEntity): JSONObject = JSONObject().apply {
        put("key", entity.key)
        entity.canonicalBookId?.let { put("canonicalBookId", it) }
        entity.canonicalSeriesId?.let { put("canonicalSeriesId", it) }
        put("sourceId", entity.sourceId)
        put("remoteKey", entity.remoteKey)
        put("url", entity.url)
        entity.remoteTitle?.let { put("remoteTitle", it) }
        entity.remoteAuthor?.let { put("remoteAuthor", it) }
        entity.remoteOrder?.takeIf { it.isFinite() }?.let { put("remoteOrder", it) }
        if (entity.confidence.isFinite()) put("confidence", entity.confidence.toDouble())
        put("firstSeenAt", entity.firstSeenAt)
        put("lastSeenAt", entity.lastSeenAt)
        entity.lastCheckedAt?.let { put("lastCheckedAt", it) }
    }

    private fun encodeSeriesMatchDecision(entity: SeriesMatchDecisionEntity): JSONObject = JSONObject().apply {
        put("canonicalSeriesId", entity.canonicalSeriesId)
        put("sourceId", entity.sourceId)
        put("remoteKey", entity.remoteKey)
        put("decision", entity.decision)
        entity.relationship?.let { put("relationship", it) }
        entity.confidence?.takeIf { it.isFinite() }?.let { put("confidence", it.toDouble()) }
        put("decidedAt", entity.decidedAt)
    }

    private fun encodeBookMatchDecision(entity: BookMatchDecisionEntity): JSONObject = JSONObject().apply {
        put("canonicalSeriesId", entity.canonicalSeriesId)
        put("sourceId", entity.sourceId)
        put("remoteKey", entity.remoteKey)
        entity.candidateCanonicalBookId?.let { put("candidateCanonicalBookId", it) }
        put("decision", entity.decision)
        entity.confidence?.takeIf { it.isFinite() }?.let { put("confidence", it.toDouble()) }
        put("decidedAt", entity.decidedAt)
    }

    private fun <T> decodeArray(root: JSONObject, key: String, mapper: (JSONObject) -> T?): List<T>? {
        if (!root.has(key) || root.isNull(key)) return emptyList()
        val array = root.opt(key) as? JSONArray ?: return null
        val out = ArrayList<T>(array.length())
        for (i in 0 until array.length()) {
            val item = array.opt(i) as? JSONObject ?: return null
            out += mapper(item) ?: return null
        }
        return out
    }

    private fun decodeSeriesSource(o: JSONObject): SeriesSourceEntity? {
        val canonicalSeriesId = o.requiredString("canonicalSeriesId") ?: return null
        val sourceId = o.requiredString("sourceId") ?: return null
        val remoteKey = o.requiredString("remoteKey") ?: return null
        val url = o.requiredString("url") ?: return null
        if (!o.hasValidOptionalString("remoteTitle")) return null
        val remoteTitle = o.opt("remoteTitle") as? String
        val relationship = if (!o.has("relationship") || o.isNull("relationship")) {
            "SAME_SERIES"
        } else {
            o.requiredString("relationship") ?: return null
        }
        val confidence = o.optionalFloatOrDefault("confidence", 1f) ?: return null
        val userVerified = o.optionalBooleanOrDefault("userVerified", false) ?: return null
        val firstSeenAt = o.optionalLongOrDefault("firstSeenAt", 0L) ?: return null
        val lastSeenAt = o.optionalLongOrDefault("lastSeenAt", 0L) ?: return null
        if (!o.hasValidOptionalLong("lastCheckedAt")) return null
        val lastCheckedAt = o.readOptionalLong("lastCheckedAt")
        return SeriesSourceEntity(
            canonicalSeriesId = canonicalSeriesId,
            sourceId = sourceId,
            remoteKey = remoteKey,
            url = url,
            remoteTitle = remoteTitle,
            relationship = relationship,
            confidence = confidence,
            userVerified = userVerified,
            firstSeenAt = firstSeenAt,
            lastSeenAt = lastSeenAt,
            lastCheckedAt = lastCheckedAt
        )
    }

    private fun decodeBookSource(o: JSONObject): BookSourceEntity? {
        val key = o.requiredString("key") ?: return null
        if (!o.hasValidOptionalString("canonicalBookId")) return null
        if (!o.hasValidOptionalString("canonicalSeriesId")) return null
        val sourceId = o.requiredString("sourceId") ?: return null
        val remoteKey = o.requiredString("remoteKey") ?: return null
        val url = o.requiredString("url") ?: return null
        if (!o.hasValidOptionalString("remoteTitle")) return null
        if (!o.hasValidOptionalString("remoteAuthor")) return null
        if (!o.hasValidOptionalDouble("remoteOrder")) return null
        val confidence = o.optionalFloatOrDefault("confidence", 1f) ?: return null
        val firstSeenAt = o.optionalLongOrDefault("firstSeenAt", 0L) ?: return null
        val lastSeenAt = o.optionalLongOrDefault("lastSeenAt", 0L) ?: return null
        if (!o.hasValidOptionalLong("lastCheckedAt")) return null
        return BookSourceEntity(
            key = key,
            canonicalBookId = o.opt("canonicalBookId") as? String,
            canonicalSeriesId = o.opt("canonicalSeriesId") as? String,
            sourceId = sourceId,
            remoteKey = remoteKey,
            url = url,
            remoteTitle = o.opt("remoteTitle") as? String,
            remoteAuthor = o.opt("remoteAuthor") as? String,
            remoteOrder = o.readOptionalDouble("remoteOrder"),
            confidence = confidence,
            firstSeenAt = firstSeenAt,
            lastSeenAt = lastSeenAt,
            lastCheckedAt = o.readOptionalLong("lastCheckedAt")
        )
    }

    private fun decodeSeriesMatchDecision(o: JSONObject): SeriesMatchDecisionEntity? {
        val canonicalSeriesId = o.requiredString("canonicalSeriesId") ?: return null
        val sourceId = o.requiredString("sourceId") ?: return null
        val remoteKey = o.requiredString("remoteKey") ?: return null
        val decision = o.requiredString("decision") ?: return null
        if (!o.hasValidOptionalString("relationship")) return null
        if (!o.hasValidOptionalFloat("confidence")) return null
        val decidedAt = o.optionalLongOrDefault("decidedAt", 0L) ?: return null
        return SeriesMatchDecisionEntity(
            canonicalSeriesId = canonicalSeriesId,
            sourceId = sourceId,
            remoteKey = remoteKey,
            decision = decision,
            relationship = o.opt("relationship") as? String,
            confidence = o.readOptionalFloat("confidence"),
            decidedAt = decidedAt
        )
    }

    private fun decodeBookMatchDecision(o: JSONObject): BookMatchDecisionEntity? {
        val canonicalSeriesId = o.requiredString("canonicalSeriesId") ?: return null
        val sourceId = o.requiredString("sourceId") ?: return null
        val remoteKey = o.requiredString("remoteKey") ?: return null
        if (!o.hasValidOptionalString("candidateCanonicalBookId")) return null
        val decision = o.requiredString("decision") ?: return null
        if (!o.hasValidOptionalFloat("confidence")) return null
        val decidedAt = o.optionalLongOrDefault("decidedAt", 0L) ?: return null
        return BookMatchDecisionEntity(
            canonicalSeriesId = canonicalSeriesId,
            sourceId = sourceId,
            remoteKey = remoteKey,
            candidateCanonicalBookId = o.opt("candidateCanonicalBookId") as? String,
            decision = decision,
            confidence = o.readOptionalFloat("confidence"),
            decidedAt = decidedAt
        )
    }

    private fun JSONObject.requiredString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = opt(key) as? String ?: return null
        return value.takeIf { it.isNotBlank() }
    }

    private fun JSONObject.hasValidOptionalString(key: String): Boolean =
        !has(key) || isNull(key) || opt(key) is String

    private fun JSONObject.optionalBooleanOrDefault(key: String, default: Boolean): Boolean? {
        if (!has(key) || isNull(key)) return default
        return opt(key) as? Boolean
    }

    private fun JSONObject.hasValidOptionalLong(key: String): Boolean {
        if (!has(key) || isNull(key)) return true
        val value = opt(key) as? Number ?: return false
        return value is Int || value is Long || value.toDouble().isFinite()
    }

    private fun JSONObject.readOptionalLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return (opt(key) as? Number)?.toLong()
    }

    private fun JSONObject.optionalLongOrDefault(key: String, default: Long): Long? {
        if (!has(key) || isNull(key)) return default
        if (!hasValidOptionalLong(key)) return null
        return (opt(key) as Number).toLong()
    }

    private fun JSONObject.hasValidOptionalFloat(key: String): Boolean {
        if (!has(key) || isNull(key)) return true
        val value = opt(key) as? Number ?: return false
        return value.toFloat().isFinite()
    }

    private fun JSONObject.readOptionalFloat(key: String): Float? {
        if (!has(key) || isNull(key)) return null
        return (opt(key) as? Number)?.toFloat()
    }

    private fun JSONObject.optionalFloatOrDefault(key: String, default: Float): Float? {
        if (!has(key) || isNull(key)) return default
        if (!hasValidOptionalFloat(key)) return null
        return (opt(key) as Number).toFloat()
    }

    private fun JSONObject.hasValidOptionalDouble(key: String): Boolean {
        if (!has(key) || isNull(key)) return true
        val value = opt(key) as? Number ?: return false
        return value.toDouble().isFinite()
    }

    private fun JSONObject.readOptionalDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        return (opt(key) as? Number)?.toDouble()
    }
}
