package org.audoiboo.tracker.tts

import org.junit.Assert.assertEquals
import org.junit.Test

class TtsForegroundTypePolicyTest {
    @Test fun usesMediaProcessingOnApi35AndAbove() {
        assertEquals(TtsForegroundTypePolicy.TYPE_MEDIA_PROCESSING, TtsForegroundTypePolicy.foregroundServiceType(35))
        assertEquals(TtsForegroundTypePolicy.TYPE_MEDIA_PROCESSING, TtsForegroundTypePolicy.foregroundServiceType(37))
    }

    @Test fun usesDataSyncOnApi34() {
        assertEquals(TtsForegroundTypePolicy.TYPE_DATA_SYNC, TtsForegroundTypePolicy.foregroundServiceType(34))
    }

    @Test fun omitsExplicitTypeBelowApi34() {
        assertEquals(TtsForegroundTypePolicy.TYPE_NONE, TtsForegroundTypePolicy.foregroundServiceType(33))
        assertEquals(TtsForegroundTypePolicy.TYPE_NONE, TtsForegroundTypePolicy.foregroundServiceType(29))
    }
}
