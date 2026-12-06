package com.hipotv.player

import android.app.Application
import android.media.MediaScannerConnection
import android.net.Uri
import android.text.format.Formatter
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

data class FileItem(val file: File, val isFolder: Boolean, val size: Long, val modified: Long)

data class Clipboard(val files: List<File>, val move: Boolean)

data class FileProgress(val label: String, val done: Long, val total: Long)

data class FilesState(
    val roots: List<StorageRoot> = emptyList(),
    val root: StorageRoot? = null,
    val folder: File? = null,
    val items: List<FileItem> = emptyList(),
    val loading: Boolean = false,
    val error: String = "",
    val query: String = "",
    val sort: FileSort = FileSort.NAME,
    val showHidden: Boolean = false,
    val selecting: Boolean = false,
    val selected: Set<File> = emptySet(),
    val clipboard: Clipboard? = null,
    val message: String = "",
    /** Which row should take focus after the screen's own navigation. */
    val focusPath: String? = null,
    val focusSerial: Int = 0,
)

private const val SEARCH_LIMIT = 500

class FilesViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = (app as HipoApp).db.videos()
    private val verifier = AndroidMediaVerifier(app)
    val state = MutableStateFlow(FilesState())
    val progress = MutableStateFlow<FileProgress?>(null)

    /** Counts file changes the video library should be rescanned for. */
    val libraryChanges = MutableStateFlow(0)

    private var loadJob: Job? = null
    private var operation: Job? = null

    @Volatile
    private var cancelRequested = false

    private fun item(file: File): FileItem {
        val folder = file.isDirectory
        return FileItem(file, folder, if (folder) 0 else file.length(), file.lastModified())
    }

    /** Reads the drives and the current folder or search again. */
    fun refresh(takeFocus: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            state.update { it.copy(loading = true) }
            val before = state.value
            val result = withContext(Dispatchers.IO) {
                val roots = StorageAccess.roots(getApplication())
                val root = roots.firstOrNull { it.dir == before.root?.dir }
                val folder = if (root == null) null else before.folder
                val files = when {
                    folder == null -> emptyList<File>()
                    before.query.isNotEmpty() -> FileSystem.search(
                        folder, before.query, before.showHidden, SEARCH_LIMIT,
                    ) { !isActive }.let { FileSystem.sorted(it, before.sort) }
                    else -> FileSystem.list(folder, before.sort, before.showHidden)
                }
                Triple(roots, root, files?.map { item(it) })
            }
            val (roots, root, items) = result
            state.update { now ->
                val folder = if (root == null) null else now.folder
                val shown = items.orEmpty()
                now.copy(
                    roots = roots,
                    root = root,
                    folder = folder,
                    items = shown,
                    loading = false,
                    error = if (items == null) "Cannot open this folder. The drive may be disconnected." else "",
                    selected = now.selected.intersect(shown.map { it.file }.toSet()),
                    focusSerial = if (takeFocus) now.focusSerial + 1 else now.focusSerial,
                )
            }
        }
    }

    private fun navigate(root: StorageRoot?, folder: File?, focus: String? = null) {
        state.update {
            it.copy(
                root = root, folder = folder, items = emptyList(), query = "", error = "",
                selecting = false, selected = emptySet(), focusPath = focus,
            )
        }
        refresh(takeFocus = true)
    }

    fun openRoot(root: StorageRoot) = navigate(root, root.dir)

    fun openFolder(folder: File) = navigate(state.value.root, folder)

    fun showDrives() = navigate(null, null, state.value.root?.dir?.path)

    /** One step back: out of a search, then up a folder, then to the list of drives. */
    fun up() {
        val now = state.value
        val folder = now.folder ?: return
        when {
            now.query.isNotEmpty() -> search("")
            folder == now.root?.dir -> showDrives()
            else -> navigate(now.root, folder.parentFile, folder.path)
        }
    }

    fun search(query: String) {
        state.update {
            it.copy(query = query.trim(), selecting = false, selected = emptySet(), items = emptyList(), focusPath = null)
        }
        refresh(takeFocus = true)
    }

    fun setSort(sort: FileSort) {
        state.update { it.copy(sort = sort) }
        refresh()
    }

    fun toggleHidden() {
        state.update { it.copy(showHidden = !it.showHidden) }
        refresh()
    }

    fun setSelecting(on: Boolean) = state.update { it.copy(selecting = on, selected = emptySet()) }

    fun toggleSelected(file: File) = state.update {
        it.copy(selected = if (file in it.selected) it.selected - file else it.selected + file)
    }

    fun selectAll() = state.update { now ->
        now.copy(selected = now.items.map { it.file }.toSet())
    }

    fun toClipboard(files: List<File>, move: Boolean) = state.update {
        it.copy(clipboard = Clipboard(files, move), selecting = false, selected = emptySet(), message = "")
    }

    fun clearClipboard() = state.update { it.copy(clipboard = null) }

    fun cancelOperation() {
        cancelRequested = true
    }

    private fun report(message: String) = state.update { it.copy(message = message) }

    /** Runs one file operation at a time off the main thread, then updates the library. */
    private fun operate(block: suspend (MutableList<String>) -> String) {
        if (operation?.isActive == true) {
            report("Wait for the current operation to finish.")
            return
        }
        cancelRequested = false
        operation = viewModelScope.launch {
            // Video files that appeared or disappeared, for Android's media index.
            val touched = mutableListOf<String>()
            try {
                report(withContext(Dispatchers.IO) { block(touched) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: FileCancelled) {
                report("Cancelled. Items finished before that were kept.")
            } catch (e: IOException) {
                Log.w("HipoTV", "File operation failed", e)
                report("Failed: ${e.message}")
            } catch (e: SecurityException) {
                Log.w("HipoTV", "File operation not allowed", e)
                report("Android does not allow changes here.")
            } finally {
                progress.value = null
                index(touched)
                refresh(takeFocus = true)
            }
        }
    }

    private fun index(paths: List<String>) {
        if (paths.isEmpty()) return
        val remaining = AtomicInteger(paths.size)
        MediaScannerConnection.scanFile(getApplication(), paths.toTypedArray(), null) { _, _ ->
            if (remaining.decrementAndGet() == 0) libraryChanges.update { it + 1 }
        }
    }

    private fun videosUnder(file: File): List<String> =
        file.walkTopDown().filter { it.isFile && Rules.isVideo(it.name) }.map { it.path }.toList()

    /** The drive holding [file], and the file's path on it. */
    private fun locate(file: File): Pair<StorageRoot, String>? =
        state.value.roots.firstNotNullOfOrNull { root ->
            FileSystem.relativePath(file, root.dir)?.let { root to it }
        }

    private suspend fun forgetVideos(file: File) {
        val (root, path) = locate(file) ?: return
        // Only this file or folder, not the whole library: a copy of 100 files used to read the library 100 times.
        for (video in dao.underPath(Rules.videoId(root.volume, path), Rules.likeEscape(Rules.videoId(root.volume, path)) + "/%")) {
            val at = video.id.substringAfter('|')
            if (video.volume == root.volume && FileSystem.movedPath(at, path, path) != null) {
                dao.removeVideo(video.id)
            }
        }
    }

    /** History, favorites and playlists follow a renamed or moved file. */
    private suspend fun relocateVideos(from: File, to: File) {
        val (fromRoot, fromPath) = locate(from) ?: return
        val (toRoot, toPath) = locate(to) ?: return
        val fromId = Rules.videoId(fromRoot.volume, fromPath)
        for (video in dao.underPath(fromId, Rules.likeEscape(fromId) + "/%")) {
            if (video.volume != fromRoot.volume) continue
            val path = FileSystem.movedPath(video.id.substringAfter('|'), fromPath, toPath) ?: continue
            dao.replaceVideo(
                video.id,
                video.copy(
                    id = Rules.videoId(toRoot.volume, path),
                    name = path.substringAfterLast('/'),
                    volume = toRoot.volume,
                    folder = path.substringBeforeLast('/', ""),
                    uri = Uri.fromFile(File(toRoot.dir, path)).toString(),
                ),
            )
        }
    }

    fun createFolder(name: String) {
        val folder = state.value.folder ?: return
        operate {
            val made = FileSystem.createFolder(folder, name)
            state.update { it.copy(focusPath = made.path) }
            "Created ${made.name}"
        }
    }

    fun rename(file: File, name: String) = operate { touched ->
        val before = videosUnder(file)
        val renamed = FileSystem.rename(file, name)
        touched += before
        touched += videosUnder(renamed)
        relocateVideos(file, renamed)
        state.update { it.copy(focusPath = renamed.path, selecting = false, selected = emptySet()) }
        "Renamed to ${renamed.name}"
    }

    fun delete(files: List<File>) {
        state.update { it.copy(selecting = false, selected = emptySet(), focusPath = null) }
        operate { touched ->
            var done = 0
            for (file in files) {
                if (cancelRequested) throw FileCancelled()
                progress.value = FileProgress("Deleting ${file.name}", done.toLong(), files.size.toLong())
                val videos = videosUnder(file)
                try {
                    FileSystem.delete(file)
                } finally {
                    touched += videos
                }
                forgetVideos(file)
                done++
            }
            "Deleted $done ${if (done == 1) "item" else "items"}"
        }
    }

    fun paste() {
        val clipboard = state.value.clipboard ?: return
        val destination = state.value.folder ?: return
        val verb = if (clipboard.move) "Moving" else "Copying"
        operate { touched ->
            val target = locate(destination)?.first
            // A move within one drive is a rename and needs no space.
            val needed = clipboard.files.sumOf {
                if (clipboard.move && locate(it)?.first?.dir == target?.dir) 0L else FileSystem.size(it)
            }
            if (needed > destination.usableSpace) {
                val size = Formatter.formatFileSize(getApplication(), needed)
                throw IOException("Not enough space: $size needed")
            }
            val total = clipboard.files.sumOf { FileSystem.size(it) }
            var written = 0L
            var done = 0
            for (source in clipboard.files) {
                progress.value = FileProgress("$verb ${source.name}", written, total)
                val advance = { bytes: Long ->
                    written += bytes
                    progress.value = FileProgress("$verb ${source.name}", written, total)
                }
                val videos = videosUnder(source)
                val result = if (clipboard.move) {
                    FileSystem.move(source, destination, advance) { cancelRequested }
                } else {
                    FileSystem.copy(source, destination, advance) { cancelRequested }
                }
                // Moving into the folder it is already in changes nothing.
                if (clipboard.move && result != source) {
                    touched += videos
                    relocateVideos(source, result)
                }
                // A retry after a later failure must not look for what has already moved.
                if (clipboard.move) {
                    state.update { it.copy(clipboard = it.clipboard?.copy(files = it.clipboard.files - source)) }
                }
                touched += videosUnder(result)
                done++
            }
            state.update { it.copy(clipboard = null) }
            "${if (clipboard.move) "Moved" else "Copied"} $done ${if (done == 1) "item" else "items"}"
        }
    }

    /** The player works from library records, so files not scanned yet are added first. */
    fun play(file: File, onReady: (List<Video>, Video) -> Unit) {
        val shown = state.value.items.map { it.file }.filter { Rules.isVideo(it.name) }
        viewModelScope.launch {
            val videos = withContext(Dispatchers.IO) {
                val known = dao.all().associateBy { it.id }
                val added = mutableListOf<Video>()
                val queue = shown.mapNotNull { entry ->
                    val (root, path) = locate(entry) ?: return@mapNotNull null
                    val id = Rules.videoId(root.volume, path)
                    val old = known[id]
                    val trusted = old?.status() in setOf(Validation.VALID, Validation.UNSUPPORTED_CODEC)
                    if (old != null && old.available && trusted && old.modifiedAt == entry.lastModified()) {
                        return@mapNotNull entry to old
                    }
                    // Not verified yet, or changed since: look inside the file before it can be queued.
                    val uri = Uri.fromFile(entry).toString()
                    val verdict = verifier.verify(
                        ScanEntry(
                            id = id, name = entry.name, uri = uri, volume = root.volume,
                            folder = path.substringBeforeLast('/', ""), size = entry.length(),
                            modified = entry.lastModified(), dateAdded = entry.lastModified(),
                        ),
                    )
                    val duration = if (verdict.durationMs > 0) verdict.durationMs else old?.duration ?: 0
                    val checked = (old ?: Video(
                        id = id, name = entry.name, uri = uri, volume = root.volume,
                        folder = path.substringBeforeLast('/', ""), size = entry.length(),
                        duration = duration, dateAdded = entry.lastModified(),
                    )).copy(
                        uri = uri, available = true, size = entry.length(), duration = duration,
                        validation = verdict.status.code, mime = verdict.mime, container = verdict.container,
                        videoCodec = verdict.videoCodec, width = verdict.width, height = verdict.height,
                        verifiedAt = System.currentTimeMillis(), modifiedAt = entry.lastModified(),
                    )
                    // A rejected file already in the library is updated so it leaves the visible library;
                    // a rejected new file is simply not stored.
                    if (old != null || verdict.status.usable) added.add(checked)
                    if (verdict.status.usable) entry to checked else null
                }
                if (added.isNotEmpty()) dao.upsert(added)
                queue
            }
            val chosen = videos.firstOrNull { it.first == file }?.second
            if (chosen == null) report("This file is not a playable video.")
            else onReady(videos.map { it.second }, chosen)
        }
    }
}
