@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import java.io.File
import java.util.Locale

/**
 * Subtitle files that sit next to a video: `Movie.mkv` + `Movie.srt`, `Movie.en.srt`, `Movie.en.forced.vtt`.
 *
 * [find] is pure (names in, matches out) so the naming rules are unit tested. [attach] is the Android part: it
 * lists the video's folder and puts the matches on the media items before the queue is handed to the player.
 * Subtitles inside the container are untouched; the Subtitles panel lists both kinds together.
 */
object SidecarSubtitles {
    data class Sidecar(
        val fileName: String,
        val mime: String,
        val language: String?,
        val label: String,
        val forced: Boolean,
        val sdh: Boolean,
    )

    private val MIME = mapOf(
        "srt" to "application/x-subrip",
        "vtt" to "text/vtt",
        "ass" to "text/x-ssa",
        "ssa" to "text/x-ssa",
    )
    private val FLAGS = setOf("forced", "sdh", "cc", "hi")
    private const val MAX_PER_VIDEO = 8
    private const val MAX_TAGS = 4

    /** How many queue entries around the starting one are searched. A queue can hold thousands of videos. */
    const val WINDOW = 30

    /** The subtitle files among [siblings] that belong to the video called [videoFileName] (a file name, not a path). */
    fun find(videoFileName: String, siblings: List<String>, display: Locale = Locale.getDefault()): List<Sidecar> {
        val base = videoFileName.substringBeforeLast('.', videoFileName)
        if (base.isEmpty()) return emptyList()
        val found = mutableListOf<Sidecar>()
        for (name in siblings) {
            if (name.equals(videoFileName, ignoreCase = true)) continue
            val ext = name.substringAfterLast('.', "").lowercase()
            val mime = MIME[ext] ?: continue
            val stem = name.dropLast(ext.length + 1)
            val tags = when {
                stem.equals(base, ignoreCase = true) -> emptyList()
                stem.startsWith("$base.", ignoreCase = true) ->
                    stem.substring(base.length + 1).split('.').filter { it.isNotEmpty() }
                else -> continue
            }
            if (tags.size > MAX_TAGS) continue
            val language = tags.firstOrNull { it.length in 2..3 && it.all(Char::isLetter) && it.lowercase() !in FLAGS }
                ?.lowercase()
            val forced = tags.any { it.equals("forced", ignoreCase = true) }
            val sdh = tags.any { it.lowercase() in setOf("sdh", "cc", "hi") }
            val extra = tags.filter {
                it.lowercase() !in FLAGS && !it.equals(language, ignoreCase = true)
            }
            val label = buildString {
                append(language?.let { languageName(it, display) } ?: extra.joinToString(" ").ifEmpty { "External" })
                if (forced) append(" (forced)")
                if (sdh) append(" (SDH)")
            }
            found += Sidecar(name, mime, language, label, forced, sdh)
        }
        return found
            .sortedWith(compareBy({ it.language ?: "~" }, { it.fileName.lowercase() }))
            .take(MAX_PER_VIDEO)
            .let(::uniqueLabels)
    }

    private fun languageName(code: String, display: Locale): String {
        val name = Locale(code).getDisplayLanguage(display)
        return if (name.isEmpty() || name.equals(code, ignoreCase = true)) code.uppercase() else name
    }

    /** Two files with the same label (for example two `.en.srt` encodings) must still be told apart in the panel. */
    private fun uniqueLabels(list: List<Sidecar>): List<Sidecar> {
        val seen = mutableMapOf<String, Int>()
        return list.map {
            val n = (seen[it.label] ?: 0) + 1
            seen[it.label] = n
            if (n == 1) it else it.copy(label = "${it.label} $n")
        }
    }

    /**
     * Returns [items] with the sidecar subtitles of the videos around [centre] attached. Blocking: call it off the
     * main thread. A video whose file cannot be resolved, or whose folder cannot be listed, keeps its item as is.
     */
    fun attach(context: Context, videos: List<Video>, centre: Int, items: List<MediaItem>): List<MediaItem> {
        if (videos.size != items.size) return items
        val out = items.toMutableList()
        val listings = HashMap<String, List<String>>()
        val from = (centre - WINDOW).coerceAtLeast(0)
        val to = (centre + WINDOW).coerceAtMost(videos.lastIndex)
        for (i in from..to) {
            try {
                val path = PlaybackSources.pathFor(context, Uri.parse(videos[i].uri)) ?: continue
                val file = File(path)
                val folder = file.parentFile ?: continue
                val names = listings.getOrPut(folder.path) { folder.list()?.toList().orEmpty() }
                val matches = find(file.name, names)
                if (matches.isEmpty()) continue
                out[i] = items[i].buildUpon()
                    .setSubtitleConfigurations(matches.map { toConfiguration(folder, it) })
                    .build()
            } catch (e: Exception) {
                AppLog.w("Subtitles", "sidecar lookup failed", e)
            }
        }
        return out
    }

    private fun toConfiguration(folder: File, s: Sidecar): MediaItem.SubtitleConfiguration =
        MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(File(folder, s.fileName)))
            .setMimeType(s.mime)
            .setLanguage(s.language)
            .setLabel(s.label)
            .setSelectionFlags(if (s.forced) C.SELECTION_FLAG_FORCED else 0)
            .setRoleFlags(if (s.sdh) C.ROLE_FLAG_CAPTION else C.ROLE_FLAG_SUBTITLE)
            .build()
}
