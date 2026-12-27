package com.hipotv.player

import android.app.Application
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = (app as HipoApp).db.videos()
    val scanner = Scanner(app)
    /** Null until the database has been read, which is when placeholders are shown. */
    val videos: StateFlow<List<Video>?> =
        dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    /**
     * What the screens show, derived from [videos] on a background thread. Every database change used to
     * be re-derived on the main thread inside composition, including the progress write that happens every
     * ten seconds during playback. [mapLatest] drops a result that is already out of date, so a burst of
     * writes (a scan) costs one derivation, not one per write. Null until the first read finishes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val library: StateFlow<LibraryView?> = videos
        .mapLatest { rows -> rows?.let { LibraryView.build(it) } }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val playlists = dao.observePlaylists().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val entries = dao.observeEntries().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val scanning = MutableStateFlow(false)
    val message = MutableStateFlow("")
    /** Numbers from the last finished scan: examined, videos found, files skipped, unreadable, duration. */
    val lastScan = MutableStateFlow<ScanStats?>(null)
    private var job: Job? = null

    private val requests = ScanCoalescer()

    /** Notifications from the system media index. Many arrive together when a drive is plugged in or files are copied. */
    private val mediaChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = onChange(selfChange, null)

        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (AutoScanPolicy.relevant(uri?.toString())) mediaChanges.tryEmit(Unit)
        }
    }

    private var lastAutoScanStart: Long? = null

    init {
        // New videos and newly mounted drives show up without opening Settings. It follows the "Scan when the app
        // opens" setting: someone who turned scanning off gets no scans. See AutoScanPolicy for the timing.
        app.contentResolver.registerContentObserver(Uri.parse("content://media"), true, mediaObserver)
        viewModelScope.launch { watchMediaChanges() }
        val asked = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            val rows = videos.first { it != null }
            PlaybackLog.ui("app", "library read", "videos=${rows?.size} tookMs=${SystemClock.elapsedRealtime() - asked}")
        }
    }

    @OptIn(FlowPreview::class)
    private suspend fun watchMediaChanges() {
        mediaChanges.debounce(AutoScanPolicy.QUIET_MS).collectLatest {
            // collectLatest drops this wait when another change arrives, which starts the quiet period again.
            delay(AutoScanPolicy.waitMs(lastAutoScanStart, SystemClock.elapsedRealtime()))
            if (HipoSettings.autoScan.value) {
                lastAutoScanStart = SystemClock.elapsedRealtime()
                scan()
            }
        }
    }

    override fun onCleared() {
        getApplication<Application>().contentResolver.unregisterContentObserver(mediaObserver)
        super.onCleared()
    }

    /** Starts a scan, or queues one behind the running scan. Never two at once, and a running scan is not thrown away. */
    fun scan() {
        if (requests.request()) launchScan()
    }

    private fun launchScan() {
        job = viewModelScope.launch {
            var cancelled = false
            scanning.value = true
            message.value = "Preparing storage..."
            try {
                val cache = dao.all().associateBy { it.id }
                val stats = scanner.scan(cache, RoomLibrarySink(dao)) { message.value = it.message() }
                lastScan.value = stats
                message.value = stats.summary()
                scanning.value = false
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } catch (e: Exception) {
                AppLog.e("HipoTV", "Scan failed", e)
                message.value = "Scan could not finish. Check the storage and try again."
                scanning.value = false
            } finally {
                // Requests made while this scan ran become one more scan, started only after this one has finished.
                if (requests.finished(cancelled)) launchScan()
            }
        }
    }

    fun cancelScan() {
        requests.cancel()
        job?.cancel()
        scanning.value = false
        message.value = "Scan cancelled"
    }

    fun createPlaylist(name: String, videoId: String? = null) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = dao.insertPlaylist(Playlist(name = name.trim()))
            if (videoId != null) dao.addToPlaylist(id, videoId)
        }
    }

    fun renamePlaylist(id: Long, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { dao.renamePlaylist(id, name.trim()) }
    }

    fun deletePlaylist(id: Long) {
        viewModelScope.launch { dao.deletePlaylist(id) }
    }

    fun setInPlaylist(playlistId: Long, videoId: String, included: Boolean) {
        viewModelScope.launch {
            if (included) dao.addToPlaylist(playlistId, videoId) else dao.removeFromPlaylist(playlistId, videoId)
        }
    }

    /** Adds several videos in one go, in the order given, after what is already in the playlist. Videos already in it are skipped. */
    fun addAllToPlaylist(playlistId: Long, videoIds: List<String>) {
        if (videoIds.isEmpty()) return
        // One coroutine, one video after the other, so each gets the next free position.
        viewModelScope.launch { videoIds.forEach { dao.addToPlaylist(playlistId, it) } }
    }

    /** Stores the order shown on screen. Unavailable videos keep their membership, after these. */
    fun reorder(playlistId: Long, visibleIds: List<String>) {
        val hidden = entries.value.filter { it.playlistId == playlistId && it.videoId !in visibleIds }
        val ids = visibleIds + hidden.map { it.videoId }
        viewModelScope.launch {
            dao.upsertEntries(ids.mapIndexed { i, id -> PlaylistVideo(playlistId, id, i) })
        }
    }

    /** Runs a rename or delete off the UI thread and reports failures in plain words. */
    fun fileOperation(done: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            message.value = try {
                withContext(Dispatchers.IO) { block() }
                done
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                AppLog.w("HipoTV", "File change not allowed", e)
                "Not allowed. Choose Add folder for this location again, then retry."
            } catch (e: Exception) {
                AppLog.w("HipoTV", "File change failed", e)
                "File operation failed: ${e.message}"
            }
        }
    }

    suspend fun forget(id: String) = dao.removeVideo(id)

    suspend fun applyRename(oldId: String, renamed: Video) {
        check(renamed.id == oldId || dao.get(renamed.id)?.available != true) { "A file with that name exists" }
        dao.replaceVideo(oldId, renamed)
    }

    fun toggleFavorite(id: String) {
        viewModelScope.launch { dao.toggleFavorite(id) }
    }
}
