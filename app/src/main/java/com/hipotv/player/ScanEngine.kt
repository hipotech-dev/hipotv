package com.hipotv.player

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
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
) {
    val videos get() = valid + incompatible

    fun summary(): String {
        val parts = mutableListOf("$videos videos")
        if (invalid > 0) parts += "$invalid files skipped"
        if (incompatible > 0) parts += "$incompatible may not play"
        if (unreadable > 0) parts += "$unreadable unreadable"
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
 * Walks sources, verifies only what is new or changed, and writes results in batches.
 * Videos are marked missing only on volumes whose every source finished, so a USB drive pulled
 * mid-scan never makes its library disappear.
 */
class ScanEngine(
    private val verifier: MediaVerifier,
    private val clock: () -> Long = System::currentTimeMillis,
    private val batchSize: Int = 100,
) {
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

        fun progress(phase: ScanPhase, label: String) = onProgress(
            ScanProgress(phase, label, examined, valid + incompatible, invalid, unreadable, clock() - start),
        )
        fun count(s: Validation) {
            when (s) {
                Validation.VALID, Validation.UNVERIFIED -> valid++
                Validation.UNSUPPORTED_CODEC -> incompatible++
                Validation.NOT_VIDEO -> invalid++
                Validation.UNREADABLE -> unreadable++
            }
        }

        try {
            progress(ScanPhase.PREPARING, "")
            for (source in sources) {
                coroutineContext.ensureActive()
                allVolumes += source.volumes
                progress(ScanPhase.SCANNING, source.label)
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
                        } else {
                            when (change) {
                                Change.NEW -> newV++
                                Change.MODIFIED -> modified++
                                Change.RETURNED -> returned++
                                else -> {}
                            }
                            progress(ScanPhase.VERIFYING, source.label)
                            val verdict = safeVerify(entry)
                            val video = build(old, entry, verdict, change)
                            count(video.status())
                            batch += video
                        }
                        if (batch.size >= batchSize) { sink.apply(batch.toList()); batch.clear() }
                        if (examined % 25 == 0) progress(ScanPhase.SCANNING, source.label)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failed++
                    failedVolumes += source.volumes
                }
            }
        } catch (e: CancellationException) {
            // Keep what was verified so far; nothing is marked missing.
            withContext(NonCancellable) { if (batch.isNotEmpty()) sink.apply(batch.toList()) }
            throw e
        }

        progress(ScanPhase.UPDATING, "")
        if (batch.isNotEmpty()) { sink.apply(batch.toList()); batch.clear() }
        val complete = allVolumes - failedVolumes
        val missing = cache.values.filter { it.available && it.volume in complete && it.id !in seen }.map { it.id }
        if (missing.isNotEmpty()) sink.markMissing(missing)

        val stats = ScanStats(
            examined, newV, unchanged, modified, returned, missing.size, valid, incompatible,
            invalid, unreadable, duplicates, failed, clock() - start,
        )
        onProgress(ScanProgress(ScanPhase.DONE, "", examined, stats.videos, invalid, unreadable, stats.elapsedMs))
        return stats
    }

    private suspend fun safeVerify(entry: ScanEntry): Verdict = try {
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
}
