package com.hipotv.player

import java.net.URLDecoder
import java.net.URLEncoder

/** The playback queue as saved between sessions: video ids, current index and position. */
data class SavedQueue(val ids: List<String>, val index: Int, val positionMs: Long)

/** Text form of [SavedQueue] for SharedPreferences. Free of Android types so it can be unit tested. */
object QueueStore {
    fun encode(q: SavedQueue): String =
        (listOf(q.index.toString(), q.positionMs.toString()) + q.ids.map { URLEncoder.encode(it, "UTF-8") })
            .joinToString("\n")

    /** Null for anything missing, damaged or inconsistent. Never throws. */
    fun decode(text: String?): SavedQueue? {
        if (text.isNullOrEmpty()) return null
        val lines = text.split('\n')
        if (lines.size < 3) return null
        val index = lines[0].toIntOrNull() ?: return null
        val position = lines[1].toLongOrNull() ?: return null
        val ids = decodeIdLines(lines.drop(2)) ?: return null
        return validated(ids, index, position)
    }

    /*
     * Split form. The list of ids can hold the whole library and changes only when the queue does; the index
     * and position change every few seconds. Saving them apart means a position update writes a few bytes
     * instead of re-encoding and rewriting the entire queue.
     */

    fun encodeIds(ids: List<String>): String = ids.joinToString("\n") { URLEncoder.encode(it, "UTF-8") }

    fun encodeState(index: Int, positionMs: Long): String = "$index\n$positionMs"

    /** Null for anything missing, damaged or inconsistent. Never throws. */
    fun decodeSplit(idsText: String?, stateText: String?): SavedQueue? {
        if (idsText.isNullOrEmpty() || stateText.isNullOrEmpty()) return null
        val state = stateText.split('\n')
        if (state.size != 2) return null
        val index = state[0].toIntOrNull() ?: return null
        val position = state[1].toLongOrNull() ?: return null
        val ids = decodeIdLines(idsText.split('\n')) ?: return null
        return validated(ids, index, position)
    }

    private fun decodeIdLines(lines: List<String>): List<String>? =
        runCatching { lines.map { URLDecoder.decode(it, "UTF-8") } }.getOrNull()

    private fun validated(ids: List<String>, index: Int, position: Long): SavedQueue? {
        if (ids.any { it.isEmpty() } || index !in ids.indices || position < 0) return null
        return SavedQueue(ids, index, position)
    }
}

/** Rebuilds a saved queue from separately written parts, and refuses anything that does not agree. */
object QueueAssembly {
    /**
     * The queue rows and the state row are written separately (the queue only when it changes). A write cut
     * short between them can leave a position that points into another queue. When the media id at [index] is
     * not [mediaId], the id is looked up instead; if it is gone the whole saved queue is dropped rather than
     * resuming the wrong video.
     */
    fun assemble(ids: List<String>, mediaId: String, index: Int, positionMs: Long): SavedQueue? {
        if (ids.isEmpty() || ids.any { it.isEmpty() } || mediaId.isEmpty() || positionMs < 0) return null
        if (index in ids.indices && ids[index] == mediaId) return SavedQueue(ids, index, positionMs)
        val found = ids.indexOf(mediaId)
        // The position belonged to the video, not to the slot, so it is still right once the video is found.
        return if (found >= 0) SavedQueue(ids, found, positionMs) else null
    }
}
