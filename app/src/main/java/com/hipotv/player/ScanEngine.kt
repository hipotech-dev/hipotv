package com.hipotv.player

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

enum class ScanPhase { PREPARING, SCANNING, VERIFYING, UPDATING, DONE }

/** A candidate file found by a [ScanSource]. [id] is stable across rescans and sources. */
data class ScanEntry(
    val id: String,
    val name: String,
    val uri: String,
    val volume: String,
    val folder: String,
    val size: Long,
    val modified: Long,
    val dateAdded: Long,
    val mime: String? = null,
    val duration: Long = 0,
)

/** A place to look for videos. [volumes] are the volumes this source is responsible for. */
class ScanSource(val label: String, val volumes: Set<String>, val entries: () -> Sequence<ScanEntry>)

fun interface MediaVerifier {
    suspend fun verify(entry: ScanEntry): Verdict
}

interface LibrarySink {
    suspend fun apply(batch: List<Video>)
    suspend fun markMissing(ids: List<String>)

    /**
     * A file that vanished from [oldId] reappeared as [newId] (renamed or moved). The sink carries favorites,
     * history, position and playlist membership over. Optional, so sinks that do not store user data can ignore it.
     */
    suspend fun relink(oldId: String, newId: String) {}
}

data class ScanProgress(
    val phase: ScanPhase,
    val label: String = "",
    val examined: Int = 0,
    val videos: Int = 0,
    val skipped: Int = 0,
    val problems: Int = 0,
    val elapsedMs: Long = 0,
) {
    fun message(): String = when (phase) {
        ScanPhase.PREPARING -> "Preparing storage..."
        ScanPhase.SCANNING -> "Scanning $label..."
        ScanPhase.VERIFYING -> "Verifying media files... $examined checked, $videos videos"
        ScanPhase.UPDATING -> "Updating library..."
        ScanPhase.DONE -> "Scan completed."
    }
}

data class ScanStats(
    val examined: Int = 0,
    val newVideos: Int = 0,
    val unchanged: Int = 0,
    val modified: Int = 0,
    val returned: Int = 0,
    val removed: Int = 0,
    val valid: Int = 0,
    val incompatible: Int = 0,
    val invalid: Int = 0,
    val unreadable: Int = 0,
    val duplicates: Int = 0,
    val failedSources: Int = 0,
    val elapsedMs: Long = 0,
    /** Files recognised as renamed or moved: their favorites and history were kept. Not counted in [removed]. */
    val moved: Int = 0,
) {
    val videos get() = valid + incompatible

    fun summary(): String {
        val parts = mutableListOf("$videos videos")
        if (invalid > 0) parts += "$invalid files skipped"
        if (incompatible > 0) parts += "$incompatible may not play"
        if (unreadable > 0) parts += "$unreadable unreadable"
        if (moved > 0) parts += "$moved moved or renamed"
        if (failedSources > 0) parts += "storage disconnected, partial scan"
        parts += "${(elapsedMs / 1000).coerceAtLeast(0)} s"
        return (if (failedSources > 0) "Scan incomplete: " else "Scan completed: ") + parts.joinToString(" · ")
    }
}

enum class Change { NEW, UNCHANGED, MODIFIED, RETURNED, RETRY, LEGACY }

object ScanPlanner {
    /** Decides whether a file needs verifying again. Unchanged files are never probed. */
    fun decide(old: Video?, e: ScanEntry): Change = when {
        old == null -> Change.NEW
        old.status() == Validation.UNVERIFIED -> Change.LEGACY
        !old.available -> Change.RETURNED
        old.size != e.size || old.modifiedAt != e.modified -> Change.MODIFIED
        old.status() == Validation.UNREADABLE -> Change.RETRY
        else -> Change.UNCHANGED
    }
}

/**
 * Decides what happens when a scan is asked for while one is already running. Cancelling and restarting threw
 * away the running scan's progress every time (a file operation or a USB event could do that repeatedly); this
 * runs one scan at a time and folds any number of requests made meanwhile into a single follow-up scan, which
 * still sees changes made after the running scan passed them. Main thread only.
 */
internal class ScanCoalescer {
    private var running = false
    private var queued = false

    /** True when the caller should start a scan now. False means one is running and a follow-up is queued. */
    fun request(): Boolean {
        if (running) {
            queued = true
            return false
        }
        running = true
        return true
    }

    /** Call when a scan ends. True when another should start straight away. A cancelled scan never chains. */
    fun finished(cancelled: Boolean): Boolean {
        val again = queued && !cancelled
        queued = false
        running = again
        return again
    }

    /** The user cancelled: forget anything queued. */
    fun cancel() {
        queued = false
    }

    val isRunning: Boolean get() = running
}

/**
 * Recognises a file that was renamed or moved. Its id (volume and path) changed, so a rescan sees one new
 * file and one missing file. They are the same file when size and modification second agree, the duration
 * does not contradict it, and no other file shares that fingerprint on either side. Anything ambiguous is
 * left alone: two files are then treated as two files, which loses nothing.
 */
object RenameMatcher {
    private const val DURATION_TOLERANCE_MS = 1_000L

    private fun key(v: Video): Pair<Long, Long>? =
        if (v.size > 0 && v.modifiedAt > 0) v.size to v.modifiedAt / 1000 else null

    /** Pairs of (missing old row, newly found row). */
    fun match(missing: List<Video>, added: List<Video>): List<Pair<Video, Video>> {
        val olds = missing.filter { it.status().usable }.groupBy { key(it) }
        val news = added.filter { it.status().usable }.groupBy { key(it) }
        val out = ArrayList<Pair<Video, Video>>()
        for ((k, oldList) in olds) {
            if (k == null) continue
            val newList = news[k] ?: continue
            if (oldList.size != 1 || newList.size != 1) continue
            val o = oldList[0]
            val n = newList[0]
            if (o.duration > 0 && n.duration > 0 && kotlin.math.abs(o.duration - n.duration) > DURATION_TOLERANCE_MS) continue
            if (o.id == n.id) continue
            out += o to n
        }
        return out
    }
}

/**
 * Walks sources, verifies only what is new or changed, and writes results in batches.
 * Videos are marked missing only on volumes whose every source finished, so a USB drive pulled
 * mid-scan never makes its library disappear.
 *
 * Finding files stays sequential (it is cheap and reads one directory at a time). The expensive part, probing
 * a file with the media extractor, runs on at most [workers] coroutines at once, in windows of
 * [workers] x [WINDOW_FACTOR] files. Results are committed in discovery order from this one coroutine, so
 * counters, batches and database writes are never touched by two threads. Whatever finished before a
 * cancellation is still written.
 */
class ScanEngine(
    private val verifier: MediaVerifier,
    private val clock: () -> Long = System::currentTimeMillis,
    private val batchSize: Int = 100,
    private val workers: Int = DEFAULT_WORKERS,
) {
    init {
        require(workers >= 1) { "workers must be at least 1" }
    }

    /** A file waiting for its verdict. [verdict] is set by a worker and read after the window has finished. */
    private class Slot(val entry: ScanEntry, val old: Video?, val change: Change) {
        @Volatile var verdict: Verdict? = null
    }

    suspend fun run(
        sources: List<ScanSource>,
        cache: Map<String, Video>,
        sink: LibrarySink,
        onProgress: (ScanProgress) -> Unit = {},
    ): ScanStats {
        val start = clock()
        var examined = 0; var newV = 0; var unchanged = 0; var modified = 0; var returned = 0
        var valid = 0; var incompatible = 0; var invalid = 0; var unreadable = 0
        var duplicates = 0; var failed = 0
        val seen = HashSet<String>()
        val allVolumes = HashSet<String>()
        val failedVolumes = HashSet<String>()
        val batch = ArrayList<Video>()
        val added = ArrayList<Video>()
        val pending = ArrayList<Slot>()
        val gate = Semaphore(workers)
        val window = workers * WINDOW_FACTOR
        var lastProgress = -PROGRESS_INTERVAL_MS

        fun progress(phase: ScanPhase, label: String, force: Boolean = false) {
            val now = clock()
            // Verifying reports on every file; the screen only needs a few updates a second.
            if (!force && now - lastProgress < PROGRESS_INTERVAL_MS) return
            lastProgress = now
            onProgress(ScanProgress(phase, label, examined, valid + incompatible, invalid, unreadable, now - start))
        }
        fun count(s: Validation) {
            when (s) {
                Validation.VALID, Validation.UNVERIFIED -> valid++
                Validation.UNSUPPORTED_CODEC -> incompatible++
                Validation.NOT_VIDEO -> invalid++
                Validation.UNREADABLE -> unreadable++
            }
        }

        /** Turns finished verdicts into rows, in the order the files were found. Unfinished slots are dropped. */
        fun commit(slots: List<Slot>) {
            for (slot in slots) {
                val verdict = slot.verdict ?: continue
                val video = build(slot.old, slot.entry, verdict, slot.change)
                count(video.status())
                batch += video
                if (slot.change == Change.NEW) added += video
            }
        }

        suspend fun flushBatch() {
            if (batch.isNotEmpty()) { sink.apply(batch.toList()); batch.clear() }
        }

        /** Probes the pending files on at most [workers] coroutines. Commits whatever finished, even if cancelled. */
        suspend fun verifyPending() {
            if (pending.isEmpty()) return
            val slots = pending.toList()
            pending.clear()
            try {
                coroutineScope {
                    for (slot in slots) launch { gate.withPermit { slot.verdict = safeVerify(slot.entry) } }
                }
            } finally {
                commit(slots)
            }
            if (batch.size >= batchSize) flushBatch()
        }

        try {
            progress(ScanPhase.PREPARING, "", force = true)
            for (source in sources) {
                coroutineContext.ensureActive()
                allVolumes += source.volumes
                progress(ScanPhase.SCANNING, source.label, force = true)
                try {
                    for (entry in source.entries()) {
                        coroutineContext.ensureActive()
                        examined++
                        if (!seen.add(entry.id)) { duplicates++; continue }
                        val old = cache[entry.id]
                        val change = ScanPlanner.decide(old, entry)
                        if (change == Change.UNCHANGED && old != null) {
                            unchanged++
                            count(old.status())
                            if (old.uri != entry.uri) batch += old.copy(uri = entry.uri)
                            if (batch.size >= batchSize) flushBatch()
                        } else {
                            when (change) {
                                Change.NEW -> newV++
                                Change.MODIFIED -> modified++
                                Change.RETURNED -> returned++
                                else -> {}
                            }
                            pending += Slot(entry, old, change)
                            progress(ScanPhase.VERIFYING, source.label)
                            if (pending.size >= window) verifyPending()
                        }
                        if (examined % 25 == 0) progress(ScanPhase.SCANNING, source.label)
                    }
                    // The source is finished; its last partial window must not wait for another source.
                    verifyPending()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A source failed midway. Files already found in this window are still verified and kept.
                    try {
                        verifyPending()
                    } catch (c: CancellationException) {
                        throw c
                    } catch (ignored: Exception) {
                        // Best effort: the source already failed, so the scan is reported as partial.
                    }
                    failed++
                    failedVolumes += source.volumes
                }
            }
        } catch (e: CancellationException) {
            // Keep what was verified so far; nothing is marked missing.
            withContext(NonCancellable) { flushBatch() }
            throw e
        }

        progress(ScanPhase.UPDATING, "", force = true)
        flushBatch()
        val complete = allVolumes - failedVolumes
        val missing = cache.values.filter { it.available && it.volume in complete && it.id !in seen }

        // A renamed or moved file is one new row and one missing row. Join them so nothing the user saved is lost.
        val pairs = RenameMatcher.match(missing, added)
        val relinked = HashSet<String>()
        for ((old, new) in pairs) {
            try {
                sink.relink(old.id, new.id)
                relinked += old.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The old row stays and is marked missing below; nothing is deleted on a failed relink.
            }
        }
        val toMark = missing.filter { it.id !in relinked }.map { it.id }
        if (toMark.isNotEmpty()) sink.markMissing(toMark)

        val stats = ScanStats(
            examined, newV, unchanged, modified, returned, toMark.size, valid, incompatible,
            invalid, unreadable, duplicates, failed, clock() - start, relinked.size,
        )
        onProgress(ScanProgress(ScanPhase.DONE, "", examined, stats.videos, invalid, unreadable, stats.elapsedMs))
        return stats
    }

    private suspend fun safeVerify(entry: ScanEntry): Verdict = try {
        // Probing opens the file with a media extractor. While a video is starting, the drive belongs to it.
        PlaybackPriority.awaitQuiet()
        verifier.verify(entry)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Verdict(Validation.UNREADABLE)
    }

    private fun build(old: Video?, e: ScanEntry, v: Verdict, change: Change): Video {
        // A transient read failure must not hide a video that verified fine before.
        if (old != null && v.status == Validation.UNREADABLE && change != Change.MODIFIED &&
            old.status() in setOf(Validation.VALID, Validation.UNSUPPORTED_CODEC)
        ) return old.copy(available = true, uri = e.uri)

        val duration = when {
            v.durationMs > 0 -> v.durationMs
            e.duration > 0 -> e.duration
            else -> old?.duration ?: 0
        }
        val base = old ?: Video(
            id = e.id, name = e.name, uri = e.uri, volume = e.volume, folder = e.folder,
            size = e.size, duration = duration, dateAdded = e.dateAdded,
        )
        return base.copy(
            name = e.name, uri = e.uri, volume = e.volume, folder = e.folder, size = e.size,
            duration = duration, available = true,
            position = if (duration > 0 && base.position >= duration) 0 else base.position,
            validation = v.status.code,
            mime = v.mime.ifEmpty { e.mime.orEmpty() },
            container = v.container, videoCodec = v.videoCodec, width = v.width, height = v.height,
            verifiedAt = clock(), modifiedAt = e.modified,
        )
    }

    companion object {
        /** Three probes at once: enough to hide USB latency, few enough for a TV box with two or three cores. */
        const val DEFAULT_WORKERS = 3
        private const val WINDOW_FACTOR = 4
        private const val PROGRESS_INTERVAL_MS = 150L
    }
}
