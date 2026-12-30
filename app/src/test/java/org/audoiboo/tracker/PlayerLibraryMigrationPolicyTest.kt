package org.audoiboo.tracker

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLibraryMigrationPolicyTest {
    @Test fun parsesValidLegacyItemsDeduplicatesByUriAndDropsBlankUris() {
        val raw = """
            [
              {"uri":"content://a/1","name":"01.mp3","relativePath":"Download/Audoiboo/Book","bookTitle":"Book","series":"S","author":"A"},
              {"uri":"content://a/1","name":"01-new.mp3","relativePath":"Download/Audoiboo/Book","bookTitle":"null"},
              {"uri":"","name":"bad.mp3","relativePath":"Download/Audoiboo/Book"}
            ]
        """.trimIndent()

        val items = PlayerLibraryMigrationPolicy.parseLegacyJson(raw)
        assertEquals(1, items.size)
        assertEquals("01-new.mp3", items.single().name)
        assertEquals(null, items.single().bookTitle)
    }

    @Test fun returnsEmptyListOnMalformedJsonAndAvoidsDeletingLegacyPrefs() {
        assertEquals(emptyList<PlayerLibraryItem>(), PlayerLibraryMigrationPolicy.parseLegacyJson("{broken"))
        assertFalse(PlayerLibraryMigrationPolicy.shouldClearLegacyPrefs(roomCount = 0, parsedCount = 0, rawWasPresent = true))
        assertTrue(PlayerLibraryMigrationPolicy.shouldClearLegacyPrefs(roomCount = 5, parsedCount = 0, rawWasPresent = true))
        assertTrue(PlayerLibraryMigrationPolicy.shouldClearLegacyPrefs(roomCount = 0, parsedCount = 3, rawWasPresent = true))
    }

    @Test fun handlesNullBlankAndEmptyArrayInputsSafely() {
        assertEquals(emptyList<PlayerLibraryItem>(), PlayerLibraryMigrationPolicy.parseLegacyJson(null))
        assertEquals(emptyList<PlayerLibraryItem>(), PlayerLibraryMigrationPolicy.parseLegacyJson(""))
        assertEquals(emptyList<PlayerLibraryItem>(), PlayerLibraryMigrationPolicy.parseLegacyJson("[]"))
        assertFalse(PlayerLibraryMigrationPolicy.shouldClearLegacyPrefs(roomCount = 5, parsedCount = 3, rawWasPresent = false))
    }

    @Test fun roundTripsBackupJsonWithExactLegacyPrefsShape() {
        val items = listOf(
            PlayerLibraryItem(
                uri = "content://a/1",
                name = "01.mp3",
                relativePath = "Download/Audoiboo/Book",
                bookTitle = "Book",
                series = "Series",
                author = "Author"
            ),
            PlayerLibraryItem(
                uri = "content://a/2",
                name = "02.mp3",
                relativePath = "Download/Audoiboo/Book",
                bookTitle = null,
                series = null,
                author = null
            )
        )
        val backupObj = PlayerLibraryMigrationPolicy.toBackupJson(items)
        assertTrue(backupObj.has("items"))
        val rawItems = backupObj.getString("items")
        val restored = PlayerLibraryMigrationPolicy.parseLegacyJson(rawItems)
        assertEquals(items, restored)
    }

    @Test fun acceptsEmptyObjectNullItemsAndValidItemsArrayString() {
        assertTrue(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject()))
        assertTrue(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", JSONObject.NULL)))
        assertTrue(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", "[]")))
        assertTrue(
            PlayerLibraryMigrationPolicy.isValidBackupPayload(
                JSONObject().put(
                    "items",
                    """[{"uri":"content://a/1","name":"01.mp3","relativePath":"Download/Audoiboo/Book"}]"""
                )
            )
        )
    }

    @Test fun rejectsMalformedNonStringAndNonObjectElementPayloads() {
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", "{broken")))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", "")))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", """{"uri":"content://a/1"}""")))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", 123)))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", true)))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", JSONArray())))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", JSONObject())))
        assertFalse(
            PlayerLibraryMigrationPolicy.isValidBackupPayload(
                JSONObject().put("items", """[{"uri":"content://a/1"},"not-an-object"]""")
            )
        )
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", "[123]")))
        assertFalse(PlayerLibraryMigrationPolicy.isValidBackupPayload(JSONObject().put("items", "[null]")))
    }
}
