package org.audoiboo.tracker.tts

/**
 * Selects the WorkManager foreground service type constant for background TTS synthesis.
 * Values mirror [android.content.pm.ServiceInfo] constants so policy logic remains unit-testable
 * without Android framework dependencies.
 */
internal object TtsForegroundTypePolicy {
    const val TYPE_NONE = 0
    const val TYPE_DATA_SYNC = 1
    const val TYPE_MEDIA_PROCESSING = 8192

    fun foregroundServiceType(sdkInt: Int): Int = when {
        sdkInt >= 35 -> TYPE_MEDIA_PROCESSING
        sdkInt == 34 -> TYPE_DATA_SYNC
        else -> TYPE_NONE
    }
}
