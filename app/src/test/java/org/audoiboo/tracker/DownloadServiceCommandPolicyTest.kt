package org.audoiboo.tracker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadServiceCommandPolicyTest {
    @Test fun stopsForegroundWhenIntentHasNoIdOrMissingRecordOrCannotStart() {
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(null, hasId = false, hasRecord = false, canStart = false))
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_START, hasId = true, hasRecord = false, canStart = false))
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_START, hasId = true, hasRecord = true, canStart = false))
        assertFalse(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_START, hasId = true, hasRecord = true, canStart = true))
    }

    @Test fun handlesResumeControlAndUnknownActions() {
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_RESUME, hasId = false, hasRecord = true, canStart = true))
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_RESUME, hasId = true, hasRecord = false, canStart = false))
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_RESUME, hasId = true, hasRecord = true, canStart = false))
        assertFalse(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_RESUME, hasId = true, hasRecord = true, canStart = true))
        assertFalse(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_PAUSE, hasId = true, hasRecord = false, canStart = false))
        assertFalse(DownloadServiceCommandPolicy.shouldStopWhenIdle(ManagedDownloadService.ACTION_CANCEL, hasId = true, hasRecord = false, canStart = false))
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle("org.audoiboo.tracker.download.UNKNOWN", hasId = true, hasRecord = true, canStart = true))
        assertTrue(DownloadServiceCommandPolicy.shouldStopWhenIdle(null, hasId = true, hasRecord = true, canStart = true))
    }
}
