package org.audoiboo.tracker.plugin

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceMetadataBackupCodecTest {
    @Test fun roundTripsAllSourceMetadataTables() {
        val snapshot = SourceMetadataSnapshot(
            seriesSources = listOf(
                SeriesSourceEntity("s1", "baza-knig", "k1", "https://baza-knig.info/s1", "Серія", "SAME_SERIES", 0.95f, true, 100L, 200L, 300L)
            ),
            bookSources = listOf(
                BookSourceEntity("baza-knig::b1", "book1", "s1", "baza-knig", "b1", "https://baza-knig.info/b1", "Книга 1", "Автор", 1.0, 0.9f, 100L, 200L, 300L)
            ),
            seriesMatchDecisions = listOf(
                SeriesMatchDecisionEntity("s1", "knigavuhe", "k2", "USER_ACCEPTED", "SAME_SERIES", 0.88f, 400L)
            ),
            bookMatchDecisions = listOf(
                BookMatchDecisionEntity("s1", "knigavuhe", "b2", "book1", "USER_REJECTED", 0.5f, 500L)
            )
        )

        val encoded = SourceMetadataBackupCodec.encode(snapshot)
        val reparsed = JSONObject(encoded.toString())
        assertEquals(snapshot, SourceMetadataBackupCodec.decode(encoded))
        assertEquals(snapshot, SourceMetadataBackupCodec.decode(reparsed))
    }

    @Test fun roundTripsNullableFieldsAndEmptySnapshot() {
        val empty = SourceMetadataSnapshot(emptyList(), emptyList(), emptyList(), emptyList())
        assertEquals(empty, SourceMetadataBackupCodec.decode(SourceMetadataBackupCodec.encode(empty)))
        assertEquals(empty, SourceMetadataBackupCodec.decode(JSONObject()))

        val nullableSnapshot = SourceMetadataSnapshot(
            seriesSources = listOf(
                SeriesSourceEntity("s2", "knigavuhe", "k9", "https://knigavuhe.org/s2", null, "RELATED", 1f, false, 10L, 20L, null)
            ),
            bookSources = listOf(
                BookSourceEntity("knigavuhe::b9", null, null, "knigavuhe", "b9", "https://knigavuhe.org/b9", null, null, null, 0.75f, 10L, 20L, null)
            ),
            seriesMatchDecisions = listOf(
                SeriesMatchDecisionEntity("s2", "baza-knig", "k3", "REVIEW_PENDING", null, null, 30L)
            ),
            bookMatchDecisions = listOf(
                BookMatchDecisionEntity("s2", "baza-knig", "b3", null, "REVIEW_PENDING", null, 40L)
            )
        )

        val encoded = JSONObject(SourceMetadataBackupCodec.encode(nullableSnapshot).toString())
        assertEquals(nullableSnapshot, SourceMetadataBackupCodec.decode(encoded))
    }

    @Test fun rejectsMalformedSourceMetadataSection() {
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("seriesSources", "not-an-array")))
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("bookSources", 42)))
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("seriesMatchDecisions", JSONObject())))
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("bookMatchDecisions", true)))
    }

    @Test fun rejectsNonObjectArrayElements() {
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("seriesSources", JSONArray().put("bad"))))
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("bookSources", JSONArray().put(123))))
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("seriesMatchDecisions", JSONArray().put(JSONObject.NULL))))
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("bookMatchDecisions", JSONArray().put(JSONArray()))))
    }

    @Test fun rejectsMissingOrBlankRequiredKeys() {
        val validSeries = JSONObject()
            .put("canonicalSeriesId", "s1")
            .put("sourceId", "baza-knig")
            .put("remoteKey", "k1")
            .put("url", "https://baza-knig.info/s1")
        listOf("canonicalSeriesId", "sourceId", "remoteKey", "url").forEach { key ->
            val missing = JSONObject(validSeries.toString()).apply { remove(key) }
            val blank = JSONObject(validSeries.toString()).put(key, "   ")
            assertNull("missing $key", SourceMetadataBackupCodec.decode(JSONObject().put("seriesSources", JSONArray().put(missing))))
            assertNull("blank $key", SourceMetadataBackupCodec.decode(JSONObject().put("seriesSources", JSONArray().put(blank))))
        }

        val validBook = JSONObject()
            .put("key", "baza-knig::b1")
            .put("sourceId", "baza-knig")
            .put("remoteKey", "b1")
            .put("url", "https://baza-knig.info/b1")
        listOf("key", "sourceId", "remoteKey", "url").forEach { key ->
            val missing = JSONObject(validBook.toString()).apply { remove(key) }
            val blank = JSONObject(validBook.toString()).put(key, "")
            assertNull("missing $key", SourceMetadataBackupCodec.decode(JSONObject().put("bookSources", JSONArray().put(missing))))
            assertNull("blank $key", SourceMetadataBackupCodec.decode(JSONObject().put("bookSources", JSONArray().put(blank))))
        }

        val validSeriesDecision = JSONObject()
            .put("canonicalSeriesId", "s1")
            .put("sourceId", "knigavuhe")
            .put("remoteKey", "k2")
            .put("decision", "USER_ACCEPTED")
        listOf("canonicalSeriesId", "sourceId", "remoteKey", "decision").forEach { key ->
            val missing = JSONObject(validSeriesDecision.toString()).apply { remove(key) }
            val blank = JSONObject(validSeriesDecision.toString()).put(key, " ")
            assertNull("missing $key", SourceMetadataBackupCodec.decode(JSONObject().put("seriesMatchDecisions", JSONArray().put(missing))))
            assertNull("blank $key", SourceMetadataBackupCodec.decode(JSONObject().put("seriesMatchDecisions", JSONArray().put(blank))))
        }

        val validBookDecision = JSONObject()
            .put("canonicalSeriesId", "s1")
            .put("sourceId", "knigavuhe")
            .put("remoteKey", "b2")
            .put("decision", "USER_REJECTED")
        listOf("canonicalSeriesId", "sourceId", "remoteKey", "decision").forEach { key ->
            val missing = JSONObject(validBookDecision.toString()).apply { remove(key) }
            val blank = JSONObject(validBookDecision.toString()).put(key, "")
            assertNull("missing $key", SourceMetadataBackupCodec.decode(JSONObject().put("bookMatchDecisions", JSONArray().put(missing))))
            assertNull("blank $key", SourceMetadataBackupCodec.decode(JSONObject().put("bookMatchDecisions", JSONArray().put(blank))))
        }
    }

    @Test fun rejectsWrongFieldTypesInRows() {
        val badConfidence = JSONObject()
            .put("canonicalSeriesId", "s1")
            .put("sourceId", "baza-knig")
            .put("remoteKey", "k1")
            .put("url", "https://baza-knig.info/s1")
            .put("confidence", "high")
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("seriesSources", JSONArray().put(badConfidence))))

        val badVerified = JSONObject()
            .put("canonicalSeriesId", "s1")
            .put("sourceId", "baza-knig")
            .put("remoteKey", "k1")
            .put("url", "https://baza-knig.info/s1")
            .put("userVerified", "true")
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("seriesSources", JSONArray().put(badVerified))))

        val badOptionalTitle = JSONObject()
            .put("key", "baza-knig::b1")
            .put("sourceId", "baza-knig")
            .put("remoteKey", "b1")
            .put("url", "https://baza-knig.info/b1")
            .put("remoteTitle", JSONObject())
        assertNull(SourceMetadataBackupCodec.decode(JSONObject().put("bookSources", JSONArray().put(badOptionalTitle))))
    }
}
