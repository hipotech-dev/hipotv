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
        val ids = runCatching { lines.drop(2).map { URLDecoder.decode(it, "UTF-8") } }.getOrNull() ?: return null
        if (ids.any { it.isEmpty() } || index !in ids.indices || position < 0) return null
        return SavedQueue(ids, index, position)
    }
}
