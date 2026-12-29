package org.audoiboo.tracker

/**
 * Decides whether [ManagedDownloadService] should immediately tear down its foreground state
 * when idle after receiving a start command that cannot schedule or control work.
 */
internal object DownloadServiceCommandPolicy {
    fun shouldStopWhenIdle(
        action: String?,
        hasId: Boolean,
        hasRecord: Boolean,
        canStart: Boolean,
    ): Boolean {
        if (!hasId) return true
        return when (action) {
            ManagedDownloadService.ACTION_START,
            ManagedDownloadService.ACTION_RESUME -> !hasRecord || !canStart
            ManagedDownloadService.ACTION_PAUSE,
            ManagedDownloadService.ACTION_CANCEL -> false
            else -> true
        }
    }
}
