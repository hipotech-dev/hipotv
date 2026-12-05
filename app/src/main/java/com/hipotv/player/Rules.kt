package com.hipotv.player

import java.io.File
import java.security.MessageDigest

/** Pure library rules, kept free of Android types so they can be unit tested. */
object Rules {
    private val extensions = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v",
        "mpg", "mpeg", "ts", "mts", "m2ts", "3gp", "vob", "ogv",
    )
    const val INTERNAL = "primary"
    private const val WATCHED_FRACTION = 0.9

    fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in extensions

    /** Stable identity: the same file keeps its history after a USB drive is reconnected. */
    fun videoId(volume: String, path: String) = "${volume.lowercase()}|${path.trimStart('/')}"

    fun isWatched(positionMs: Long, durationMs: Long) =
        durationMs > 0 && positionMs >= durationMs * WATCHED_FRACTION

    /** Position to store: finished videos restart from the beginning. */
    fun resumePosition(positionMs: Long, durationMs: Long) =
        if (positionMs < 5_000 || isWatched(positionMs, durationMs)) 0L else positionMs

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

    fun formatDuration(ms: Long): String {
        if (ms <= 0) return "--:--"
        val s = ms / 1000
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = (s % 60).toString().padStart(2, '0')
        return if (h > 0) "$h:${m.toString().padStart(2, '0')}:$sec" else "$m:$sec"
    }
}
