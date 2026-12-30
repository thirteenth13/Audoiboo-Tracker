package org.audoiboo.tracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMediaCachePolicyTest {
    @Test fun cachesNullOrZeroEntriesToPreventRepeatedFailedProbes() {
        val cache = BoundedLruCache<String, Long?>(maxEntries = 4)
        assertFalse(cache.contains("content://broken"))
        cache.put("content://broken", null)
        assertTrue(cache.contains("content://broken"))
        assertNull(cache.get("content://broken"))
    }

    @Test fun cachesZeroDurationForUnreadableTracks() {
        val cache = BoundedLruCache<String, Long>(maxEntries = 4)
        assertFalse(cache.contains("content://unreadable"))
        cache.put("content://unreadable", 0L)
        assertTrue(cache.contains("content://unreadable"))
        assertEquals(0L, cache.get("content://unreadable"))
    }

    @Test fun evictsLeastRecentlyUsedEntriesPastCapacity() {
        val cache = BoundedLruCache<String, Long>(maxEntries = 2)
        cache.put("a", 10L)
        cache.put("b", 20L)
        assertEquals(10L, cache.get("a")) // touch "a"
        cache.put("c", 30L)
        assertTrue(cache.contains("a"))
        assertFalse(cache.contains("b"))
        assertEquals(30L, cache.get("c"))
    }

    @Test fun clearRemovesAllEntriesIncludingNegativeEntries() {
        val cache = BoundedLruCache<String, Long?>(maxEntries = 3)
        cache.put("a", 10L)
        cache.put("b", null)
        cache.clear()
        assertFalse(cache.contains("a"))
        assertFalse(cache.contains("b"))
        assertNull(cache.get("a"))
    }

    @Test fun coverCacheKeyNormalizesBookDirectoryPaths() {
        val k1 = PlayerMediaCache.coverCacheKey("Download/Audoiboo/Book 1/")
        val k2 = PlayerMediaCache.coverCacheKey("Download\\Audoiboo\\Book 1\\")
        val k3 = PlayerMediaCache.coverCacheKey("Download/Audoiboo/Book 1")
        assertEquals("Download/Audoiboo/Book 1", k1)
        assertEquals(k1, k2)
        assertEquals(k1, k3)
    }
}
