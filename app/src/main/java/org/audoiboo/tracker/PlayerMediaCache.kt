package org.audoiboo.tracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class BoundedLruCache<K, V>(private val maxEntries: Int) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val lock = Any()
    private val map = object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean {
            return size > maxEntries
        }
    }

    fun get(key: K): V? = synchronized(lock) { map[key] }

    fun contains(key: K): Boolean = synchronized(lock) { map.containsKey(key) }

    fun put(key: K, value: V) {
        synchronized(lock) {
            map[key] = value
        }
    }

    fun clear() {
        synchronized(lock) {
            map.clear()
        }
    }
}

internal object PlayerMediaCache {
    private class CoverEntry(val bitmap: Bitmap?)

    private const val DURATION_CACHE_CAPACITY = 2000
    private const val COVER_CACHE_CAPACITY = 64

    private val durationCache = BoundedLruCache<String, Long>(maxEntries = DURATION_CACHE_CAPACITY)
    private val coverCache = BoundedLruCache<String, CoverEntry>(maxEntries = COVER_CACHE_CAPACITY)

    fun cachedDurationMs(uri: Uri): Long? = durationCache.get(uri.toString())

    suspend fun durationMs(context: Context, uri: Uri): Long {
        val key = uri.toString()
        durationCache.get(key)?.let { return it }
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            durationCache.get(key)?.let { return@withContext it }
            val measured = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(appContext, uri)
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrDefault(0L).coerceAtLeast(0L)
            durationCache.put(key, measured)
            measured
        }
    }

    fun cachedCover(dirKey: String): Bitmap? = coverCache.get(normalizeDirKey(dirKey))?.bitmap

    suspend fun embeddedCover(context: Context, tracks: List<AudioTrack>, preferred: Uri? = null): Bitmap? {
        if (tracks.isEmpty()) return null
        val dirKey = normalizeDirKey(tracks.first().relativePath)
        val cacheKey = if (preferred != null) "$dirKey#$preferred" else dirKey
        coverCache.get(cacheKey)?.let { return it.bitmap }
        if (preferred != null && dirKey.isNotEmpty()) {
            val dirEntry = coverCache.get(dirKey)
            if (dirEntry != null && dirEntry.bitmap == null) return null
        }
        val appContext = context.applicationContext
        return withContext(Dispatchers.IO) {
            coverCache.get(cacheKey)?.let { return@withContext it.bitmap }
            val ordered = buildList {
                preferred?.let { p -> tracks.firstOrNull { it.uri == p }?.let(::add) }
                tracks.forEach { track -> if (none { it.uri == track.uri }) add(track) }
            }
            var decoded: Bitmap? = null
            for (track in ordered) {
                decoded = decodeEmbeddedPicture(appContext, track.uri)
                if (decoded != null) break
            }
            val entry = CoverEntry(decoded)
            coverCache.put(cacheKey, entry)
            if (preferred != null && dirKey.isNotEmpty() && (!coverCache.contains(dirKey) || decoded == null)) {
                coverCache.put(dirKey, entry)
            }
            decoded
        }
    }

    fun clear() {
        durationCache.clear()
        coverCache.clear()
    }

    private fun normalizeDirKey(path: String): String = path.replace('\\', '/').trimEnd('/')

    private fun decodeEmbeddedPicture(context: Context, uri: Uri): Bitmap? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            retriever.embeddedPicture?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()
}
