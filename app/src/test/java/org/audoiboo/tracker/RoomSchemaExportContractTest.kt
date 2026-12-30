package org.audoiboo.tracker

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSchemaExportContractTest {
    @Test fun exportsRoomSchemasForAllDatabases() {
        val base = listOf(File("schemas"), File("app/schemas")).firstOrNull(File::isDirectory)
        assertTrue("app/schemas directory must exist", base != null)
        assertTrue(File(base, "org.audoiboo.tracker.AudoibooDatabase/7.json").isFile)
        assertTrue(File(base, "org.audoiboo.tracker.plugin.SourceMetadataDatabase/3.json").isFile)
        assertTrue(File(base, "org.audoiboo.tracker.ManagedDownloadDatabase/1.json").isFile)
    }
}
