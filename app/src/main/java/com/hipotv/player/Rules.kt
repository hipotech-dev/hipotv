package com.hipotv.player

import java.io.File
import java.security.MessageDigest

/** Pure library rules, kept free of Android types so they can be unit tested. */
object Rules {
    const val INTERNAL = "primary"
    const val WATCHED_FRACTION = 0.9

    /**
     * Name-only check: true means "could be a video", never "is a video". Real verification is
     * [MediaFileValidator] plus the media inspector; the library only trusts verified files.
     */
    fun isVideo(name: String) = MediaFileValidator.isCandidate(name)

    /** Stable identity: the same file keeps its history after a USB drive is reconnected. */
    fun videoId(volume: String, path: String) = "${volume.lowercase()}|${path.trimStart('/')}"

    /**
     * Makes [text] safe inside a SQL LIKE pattern that uses `\` as its escape character. Folder names
     * with `%` or `_` in them would otherwise match unrelated rows.
     */
    fun likeEscape(text: String) = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** [fraction] is the share of the video that counts as watched; the user can change it in Settings. */
    fun isWatched(positionMs: Long, durationMs: Long, fraction: Double = WATCHED_FRACTION) =
        durationMs > 0 && positionMs >= durationMs * fraction

    /** Position to store: finished videos restart from the beginning. */
    fun resumePosition(positionMs: Long, durationMs: Long, fraction: Double = WATCHED_FRACTION) =
        if (positionMs < 5_000 || isWatched(positionMs, durationMs, fraction)) 0L else positionMs

    /** Progress worth storing, or null when the position should not overwrite what is saved. */
    data class ProgressUpdate(val position: Long, val watched: Boolean)

    fun progressUpdate(positionMs: Long, totalMs: Long, fraction: Double = WATCHED_FRACTION): ProgressUpdate? {
        // Skipping past a video must not erase where the viewer had got to.
        if (positionMs < 5_000 && !isWatched(positionMs, totalMs, fraction)) return null
        return ProgressUpdate(resumePosition(positionMs, totalMs, fraction), isWatched(positionMs, totalMs, fraction))
    }

    /** Target of a relative seek, kept inside the video. A duration of 0 or less means unknown. */
    fun seekTarget(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
        val target = (positionMs + deltaMs).coerceAtLeast(0)
        return if (durationMs > 0) target.coerceAtMost(durationMs) else target
    }

    /** New file name for a rename, keeping the extension. Null if the input is not usable. */
    fun renamed(oldName: String, input: String): String? {
        val name = input.trim()
        if (name.isEmpty() || name.startsWith('.') || name.any { it in "/\\:*?\"<>|" }) return null
        val extension = oldName.substringAfterLast('.', "")
        return if (extension.isEmpty() || name.endsWith(".$extension", true)) name else "$name.$extension"
    }

    /** Moves one item up (-1) or down (+1); out of range moves change nothing. */
    fun <T> moved(list: List<T>, index: Int, delta: Int): List<T> {
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return list
        return list.toMutableList().apply { add(target, removeAt(index)) }
    }

    /** Where to take a thumbnail: the middle, because openings are often black. */
    fun thumbnailMs(durationMs: Long) = if (durationMs > 0) durationMs / 2 else 15_000L

    /** Cache name for a video's picture. A replaced file has another size, so it gets a new one. */
    fun thumbnailKey(videoId: String, size: Long): String =
        MessageDigest.getInstance("MD5").digest("$videoId|$size".toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** The files to delete so the rest fit in [maxBytes], keeping the newest. */
    fun cacheExcess(files: List<File>, maxBytes: Long): List<File> {
        var total = 0L
        return files.sortedByDescending { it.lastModified() }.filter {
            total += it.length()
            total > maxBytes
        }
    }

    /**
     * Where a hover-preview clip begins: the viewer's place if they have one, otherwise the middle,
     * as for thumbnails. Kept far enough from the end for a full clip, and inside the video.
     */
    fun previewClipStart(positionMs: Long, durationMs: Long, clipMs: Long): Long {
        val wanted = if (positionMs > 5_000) positionMs else thumbnailMs(durationMs)
        return if (durationMs > 0) wanted.coerceAtMost((durationMs - clipMs).coerceAtLeast(0)) else wanted
    }

    const val HISTORY_MAX = 8

    /** [query] moves to the front; blanks and very short entries are ignored and repeats are merged. */
    fun historyAdded(history: List<String>, query: String, max: Int = HISTORY_MAX): List<String> {
        val q = query.trim()
        if (q.length < 2) return history
        return (listOf(q) + history.filterNot { it.equals(q, ignoreCase = true) }).take(max)
    }

    /** The next option in a list of [count], wrapping to the first. */
    fun nextIndex(current: Int, count: Int): Int = if (count <= 0) 0 else (current + 1).mod(count)

    /** Short quality label such as "1080p" or "4K". Empty when the size is unknown. */
    fun resolutionLabel(width: Int, height: Int): String = when {
        height <= 0 -> ""
        width >= 3800 || height >= 2160 -> "4K"
        height >= 1440 -> "1440p"
        height >= 1080 || width >= 1900 -> "1080p"
        height >= 720 || width >= 1260 -> "720p"
        else -> "${height}p"
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "--:--"
        val s = ms / 1000
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = (s % 60).toString().padStart(2, '0')
        return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
    }
}
