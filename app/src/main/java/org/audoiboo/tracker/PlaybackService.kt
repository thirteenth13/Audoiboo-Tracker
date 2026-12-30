package org.audoiboo.tracker

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class PlayerLibraryItem(
    val uri: String,
    val name: String,
    val relativePath: String,
    val bookTitle: String? = null,
    val series: String? = null,
    val author: String? = null
)

internal object PlayerLibrary {
    private const val PREFS = "player_library"
    private const val KEY = "items"

    // Dispatchers.IO.limitedParallelism(1) preserves FIFO launch order up to writeMutex.lock(),
    // while writeMutex enforces strict mutual exclusion across Room suspending calls.
    private val writeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val writeScope = CoroutineScope(SupervisorJob() + writeDispatcher)
    private val observeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()
    private val state = MutableStateFlow<List<PlayerLibraryItem>>(emptyList())
    private val initLock = Any()
    private val stateLock = Any()
    @Volatile private var initialized = false
    private var migrationDone = false
    private var inFlightWrites = 0

    fun observe(): StateFlow<List<PlayerLibraryItem>> = state.asStateFlow()

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            initialized = true
        }
        val app = context.applicationContext
        writeScope.launch {
            runCatching {
                writeMutex.withLock {
                    ensureMigratedLocked(app)
                    val initial = AudoibooDatabase.get(app).libraryDao().playerLibrary().map { it.toLibraryItem() }
                    synchronized(stateLock) {
                        if (inFlightWrites == 0) state.value = initial
                    }
                }
            }
            observeScope.launch {
                AudoibooDatabase.get(app).libraryDao().observePlayerLibrary().collect { rows ->
                    val mapped = rows.map { it.toLibraryItem() }
                    synchronized(stateLock) {
                        if (inFlightWrites == 0 && !writeMutex.isLocked) state.value = mapped
                    }
                }
            }
        }
    }

    fun register(context: Context, uri: Uri, name: String, relativePath: String, bookTitle: String? = null, series: String? = null, author: String? = null) {
        val uriText = uri.toString().trim()
        if (uriText.isBlank()) return
        initialize(context)
        val item = PlayerLibraryItem(uriText, name, relativePath, bookTitle, series, author)
        synchronized(stateLock) {
            val current = state.value.toMutableList()
            val index = current.indexOfFirst { it.uri == item.uri }
            if (index >= 0) current[index] = item else current.add(item)
            state.value = current
            inFlightWrites++
        }
        val app = context.applicationContext
        writeScope.launch {
            writeMutex.withLock {
                try {
                    runCatching {
                        ensureMigratedLocked(app)
                        AudoibooDatabase.get(app).libraryDao().upsertPlayerLibraryItem(item.toEntity())
                    }
                } finally {
                    onWriteFinishedLocked(app)
                }
            }
        }
    }

    fun replaceAll(context: Context, items: List<PlayerLibraryItem>) {
        initialize(context)
        val clean = deduplicate(items)
        synchronized(stateLock) {
            state.value = clean
            inFlightWrites++
        }
        val app = context.applicationContext
        writeScope.launch {
            writeMutex.withLock {
                try {
                    runCatching {
                        ensureMigratedLocked(app)
                        AudoibooDatabase.get(app).libraryDao().replacePlayerLibrary(clean.map { it.toEntity() })
                    }
                } finally {
                    onWriteFinishedLocked(app)
                }
            }
        }
    }

    suspend fun replaceAllFromRoom(context: Context, items: List<PlayerLibraryItem>) {
        val app = context.applicationContext
        initialize(app)
        val clean = deduplicate(items)
        val entities = clean.map { it.toEntity() }
        withContext(writeDispatcher) {
            writeMutex.withLock {
                val dao = AudoibooDatabase.get(app).libraryDao()
                dao.replacePlayerLibrary(entities)
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).commit()
                migrationDone = true
                val refreshed = dao.playerLibrary().map { it.toLibraryItem() }
                synchronized(stateLock) {
                    state.value = refreshed
                }
            }
        }
    }

    suspend fun exportBackupJson(context: Context): JSONObject {
        val app = context.applicationContext
        initialize(app)
        return withContext(writeDispatcher) {
            writeMutex.withLock {
                ensureMigratedLocked(app)
                val rows = AudoibooDatabase.get(app).libraryDao().playerLibrary()
                PlayerLibraryMigrationPolicy.toBackupJson(rows.map { it.toLibraryItem() })
            }
        }
    }

    fun all(context: Context): List<PlayerLibraryItem> {
        initialize(context)
        return state.value
    }

    suspend fun allFromRoom(context: Context): List<PlayerLibraryItem> {
        val app = context.applicationContext
        initialize(app)
        return withContext(writeDispatcher) {
            writeMutex.withLock {
                ensureMigratedLocked(app)
                val rows = AudoibooDatabase.get(app).libraryDao().playerLibrary().map { it.toLibraryItem() }
                synchronized(stateLock) {
                    if (inFlightWrites == 0) state.value = rows
                }
                rows
            }
        }
    }

    fun forPath(context: Context, relativeDir: String?): List<PlayerLibraryItem> {
        val all = all(context)
        return if (relativeDir.isNullOrBlank()) all else all.filter { it.relativePath.contains(relativeDir, ignoreCase = true) }
    }

    suspend fun forPathFromRoom(context: Context, relativeDir: String?): List<PlayerLibraryItem> {
        val all = allFromRoom(context)
        return if (relativeDir.isNullOrBlank()) all else all.filter { it.relativePath.contains(relativeDir, ignoreCase = true) }
    }

    private suspend fun ensureMigratedLocked(app: Context) {
        if (migrationDone) return
        val dao = AudoibooDatabase.get(app).libraryDao()
        var roomRows = dao.playerLibrary()
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY, null)
        val rawWasPresent = raw != null
        var parsedCount = 0
        if (roomRows.isEmpty() && rawWasPresent) {
            val migrated = PlayerLibraryMigrationPolicy.parseLegacyJson(raw)
            parsedCount = migrated.size
            if (migrated.isNotEmpty()) {
                dao.upsertPlayerLibraryItems(migrated.map { it.toEntity() })
                roomRows = dao.playerLibrary()
            }
        }
        if (PlayerLibraryMigrationPolicy.shouldClearLegacyPrefs(roomRows.size, parsedCount, rawWasPresent)) {
            prefs.edit().remove(KEY).apply()
        }
        migrationDone = true
    }

    private suspend fun onWriteFinishedLocked(app: Context) {
        val shouldSync = synchronized(stateLock) {
            inFlightWrites = (inFlightWrites - 1).coerceAtLeast(0)
            inFlightWrites == 0
        }
        if (shouldSync) {
            runCatching {
                val rows = AudoibooDatabase.get(app).libraryDao().playerLibrary().map { it.toLibraryItem() }
                synchronized(stateLock) {
                    if (inFlightWrites == 0) state.value = rows
                }
            }
        }
    }

    private fun deduplicate(items: List<PlayerLibraryItem>): List<PlayerLibraryItem> {
        val byUri = LinkedHashMap<String, PlayerLibraryItem>(items.size)
        items.forEach { item ->
            val uri = item.uri.trim()
            if (uri.isNotBlank()) byUri[uri] = if (uri == item.uri) item else item.copy(uri = uri)
        }
        return byUri.values.toList()
    }

    private fun PlayerLibraryItem.toEntity(): PlayerLibraryEntity = PlayerLibraryEntity(
        uri = uri,
        name = name,
        relativePath = relativePath,
        bookTitle = bookTitle,
        series = series,
        author = author
    )

    private fun PlayerLibraryEntity.toLibraryItem(): PlayerLibraryItem = PlayerLibraryItem(
        uri = uri,
        name = name,
        relativePath = relativePath,
        bookTitle = bookTitle,
        series = series,
        author = author
    )
}

class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private lateinit var player: ExoPlayer
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private lateinit var audioPrefs: SharedPreferences
    private val audioPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> applyVoiceBoost() }

    override fun onCreate() {
        super.onCreate()
        audioPrefs = getSharedPreferences("audio_enhancement", Context.MODE_PRIVATE)
        audioPrefs.registerOnSharedPreferenceChangeListener(audioPrefsListener)
        CoverCache.enqueueTrackerCovers(this)
        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                true
            )
            setHandleAudioBecomingNoisy(true)
            repeatMode = Player.REPEAT_MODE_OFF
            addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    attachVoiceBoost(audioSessionId)
                }
            })
        }
        session = MediaLibrarySession.Builder(this, player, LibraryCallback()).build()
    }

    private fun attachVoiceBoost(audioSessionId: Int) {
        loudnessEnhancer?.runCatching { release() }
        loudnessEnhancer = null
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
        loudnessEnhancer = runCatching { LoudnessEnhancer(audioSessionId) }.getOrNull()
        applyVoiceBoost()
    }

    private fun applyVoiceBoost() {
        val enhancer = loudnessEnhancer ?: return
        runCatching {
            enhancer.setTargetGain(AudioEnhancementPrefs.gainMb(this))
            enhancer.enabled = AudioEnhancementPrefs.voiceBoost(this)
        }
    }

    private fun artworkFor(item: PlayerLibraryItem, packageName: String?): Uri? {
        val remote = CoverCache.remoteUrlFor(this, item) ?: return null
        CoverCache.enqueue(this, remote)
        val cached = CoverCache.cachedUri(this, remote)
        if (cached != null && !packageName.isNullOrBlank()) {
            runCatching { grantUriPermission(packageName, cached, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        return cached ?: Uri.parse(remote)
    }

    private fun mediaItemFor(item: PlayerLibraryItem, packageName: String?): MediaItem = MediaItem.Builder()
        .setUri(item.uri)
        .setMediaId(item.uri)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(item.name)
                .setAlbumTitle(item.bookTitle ?: item.series)
                .setArtist(item.author)
                .setArtworkUri(artworkFor(item, packageName))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                .build()
        ).build()

    private fun bookFolder(series: String, title: String, items: List<PlayerLibraryItem>, packageName: String?): MediaItem {
        val first = items.firstOrNull()
        return MediaItem.Builder()
            .setMediaId(bookId(series, title))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(first?.author)
                    .setAlbumTitle(series.takeUnless { it == NO_SERIES })
                    .setArtworkUri(first?.let { artworkFor(it, packageName) })
                    .setIsBrowsable(true)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK)
                    .build()
            ).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        audioPrefs.unregisterOnSharedPreferenceChangeListener(audioPrefsListener)
        loudnessEnhancer?.runCatching { release() }
        loudnessEnhancer = null
        session?.release()
        player.release()
        session = null
        super.onDestroy()
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
            LibraryResult.ofItem(folderItem(ROOT_ID, "Audoiboo Tracker"), params)
        )

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val all = PlayerLibrary.all(this@PlaybackService)
            val packageName = browser.packageName
            val children = when {
                parentId == ROOT_ID -> all.map { it.series?.takeIf(String::isNotBlank) ?: NO_SERIES }
                    .distinct().sortedBy { it.lowercase() }.map { series -> folderItem(seriesId(series), series) }
                parentId.startsWith(SERIES_PREFIX) -> {
                    val series = Uri.decode(parentId.removePrefix(SERIES_PREFIX))
                    booksForSeries(all, series).map { (title, items) -> bookFolder(series, title, items, packageName) }
                }
                parentId.startsWith(BOOK_PREFIX) -> {
                    val (series, title) = decodeBookId(parentId) ?: ("" to "")
                    all.filter { librarySeries(it) == series && libraryBookTitle(it) == title }
                        .sortedBy { naturalAudioKey(it.name) }.map { mediaItemFor(it, packageName) }
                }
                else -> emptyList()
            }
            val from = (page * pageSize).coerceAtMost(children.size)
            val to = (from + pageSize).coerceAtMost(children.size)
            return Futures.immediateFuture(LibraryResult.ofItemList(children.subList(from, to), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val all = PlayerLibrary.all(this@PlaybackService)
            val item = when {
                mediaId == ROOT_ID -> folderItem(ROOT_ID, "Audoiboo Tracker")
                mediaId.startsWith(SERIES_PREFIX) -> Uri.decode(mediaId.removePrefix(SERIES_PREFIX)).let { folderItem(mediaId, it) }
                mediaId.startsWith(BOOK_PREFIX) -> decodeBookId(mediaId)?.let { (series, title) ->
                    val matches = all.filter { librarySeries(it) == series && libraryBookTitle(it) == title }
                    if (matches.isNotEmpty()) bookFolder(series, title, matches, browser.packageName) else null
                }
                else -> all.firstOrNull { it.uri == mediaId }?.let { mediaItemFor(it, browser.packageName) }
            }
            return if (item != null) Futures.immediateFuture(LibraryResult.ofItem(item, null))
            else Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>
        ): ListenableFuture<List<MediaItem>> {
            val all = PlayerLibrary.all(this@PlaybackService)
            val resolved = mediaItems.flatMap { requested ->
                when {
                    requested.mediaId.startsWith(BOOK_PREFIX) -> {
                        val (series, title) = decodeBookId(requested.mediaId) ?: return@flatMap emptyList()
                        all.filter { librarySeries(it) == series && libraryBookTitle(it) == title }
                            .sortedBy { naturalAudioKey(it.name) }.map { mediaItemFor(it, controller.packageName) }
                    }
                    else -> all.firstOrNull { it.uri == requested.mediaId }?.let { listOf(mediaItemFor(it, controller.packageName)) }
                        ?: if (requested.localConfiguration != null) listOf(requested) else emptyList()
                }
            }
            return Futures.immediateFuture(resolved)
        }
    }

    companion object {
        private const val ROOT_ID = "audoiboo:root"
        private const val SERIES_PREFIX = "audoiboo:series:"
        private const val BOOK_PREFIX = "audoiboo:book:"
        private const val NO_SERIES = "Без серії"

        // Used by the in-app PlayerActivity. Service/browser callbacks use mediaItemFor so cached artwork
        // can be granted to the requesting controller package (for example Android Auto).
        internal fun mediaItem(item: PlayerLibraryItem): MediaItem = MediaItem.Builder()
            .setUri(item.uri)
            .setMediaId(item.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(item.name)
                    .setAlbumTitle(item.bookTitle ?: item.series)
                    .setArtist(item.author)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK_CHAPTER)
                    .build()
            ).build()

        private fun folderItem(id: String, title: String): MediaItem = MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).build()
            ).build()

        private fun seriesId(series: String) = SERIES_PREFIX + Uri.encode(series)
        private fun bookId(series: String, title: String) = BOOK_PREFIX + Uri.encode(series) + "/" + Uri.encode(title)
        private fun decodeBookId(id: String): Pair<String, String>? {
            val value = id.removePrefix(BOOK_PREFIX)
            val slash = value.indexOf('/')
            if (slash < 0) return null
            return Uri.decode(value.substring(0, slash)) to Uri.decode(value.substring(slash + 1))
        }
        private fun librarySeries(item: PlayerLibraryItem) = item.series?.takeIf(String::isNotBlank) ?: NO_SERIES
        private fun libraryBookTitle(item: PlayerLibraryItem) = item.bookTitle?.takeIf(String::isNotBlank)
            ?: item.relativePath.replace('\\', '/').trimEnd('/').substringAfterLast('/').ifBlank { "Книга" }
        private fun booksForSeries(all: List<PlayerLibraryItem>, series: String): List<Pair<String, List<PlayerLibraryItem>>> =
            all.filter { librarySeries(it) == series }.groupBy(::libraryBookTitle).entries
                .sortedWith(compareBy<Map.Entry<String, List<PlayerLibraryItem>>> { PlayerLogic.parseBookNumber(it.key) ?: Int.MAX_VALUE }.thenBy { it.key.lowercase() })
                .map { it.key to it.value }
        private fun naturalAudioKey(name: String) = name.lowercase().replace(Regex("(\\d+)")) { it.value.padStart(12, '0') }
    }
}
