package org.audoiboo.tracker

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDavWorkerCancellationTest {
    @Test fun mapsConflictToFailureTransientToRetryAndRethrowsCancellation() {
        assertEquals("failure", WebDavSync.classifyWorkerFailure(WebDavConflictException("conflict")))
        assertEquals("retry", WebDavSync.classifyWorkerFailure(IllegalStateException("HTTP 503")))

        val rethrown = runCatching { WebDavSync.classifyWorkerFailure(CancellationException("cancelled")) }
        assertTrue(rethrown.exceptionOrNull() is CancellationException)
    }
}
