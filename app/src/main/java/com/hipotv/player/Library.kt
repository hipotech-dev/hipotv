package com.hipotv.player

/** Automatic playlists, derived from the library. Pure functions so they can be unit tested. */
data class AutoPlaylist(val title: String, val videos: List<Video>)

object Library {
    private const val LONG_MS = 20 * 60_000L
    private const val SHORT_MS = 5 * 60_000L
    private const val RECENT_LIMIT = 50

    /**
     * The only entry point to the visible library: available videos that were not rejected by
     * verification. Everything on screen and in play queues is derived from this.
     */
    fun active(v: List<Video>) = v.filter { it.available && it.status().usable }

    fun recentlyAdded(v: List<Video>) = v.sortedByDescending { it.dateAdded }.take(RECENT_LIMIT)
    fun continueWatching(v: List<Video>) = v.filter { it.position > 0 }.sortedByDescending { it.lastPlayed }
    fun history(v: List<Video>) = v.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }
    fun internal(v: List<Video>) = v.filter { it.volume == Rules.INTERNAL }
    fun external(v: List<Video>) = v.filter { it.volume != Rules.INTERNAL }
    fun favorites(v: List<Video>) = v.filter { it.favorite }

    fun search(v: List<Video>, query: String): List<Video> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return v.filter { it.name.contains(q, true) || it.folder.contains(q, true) }
    }

    /** Only playlists that contain something are returned. */
    fun playlists(v: List<Video>): List<AutoPlaylist> {
        val fixed = listOf(
            AutoPlaylist("All Videos", v),
            AutoPlaylist("Internal Storage Videos", internal(v)),
            AutoPlaylist("External Storage Videos", external(v)),
            AutoPlaylist("Recently Added", recentlyAdded(v)),
            AutoPlaylist("Recently Played", history(v).take(RECENT_LIMIT)),
            AutoPlaylist("Continue Watching", continueWatching(v)),
            AutoPlaylist("Favorites", favorites(v)),
            AutoPlaylist("Unwatched Videos", v.filter { !it.watched }),
            AutoPlaylist("Long Videos", v.filter { it.duration >= LONG_MS }),
            AutoPlaylist("Short Videos", v.filter { it.duration in 1 until SHORT_MS }),
        )
        val folders = v.groupBy { it.volume to it.folder }.map { (key, list) ->
            val drive = if (key.first == Rules.INTERNAL) "Internal" else key.first.uppercase()
            AutoPlaylist("Folder: $drive/${key.second}", list)
        }.sortedBy { it.title.lowercase() }
        val formats = v.groupBy { it.name.substringAfterLast('.', "").uppercase() }
            .filterKeys { it.isNotEmpty() }
            .map { (format, list) -> AutoPlaylist("Format: $format", list) }
            .sortedBy { it.title }
        return (fixed + folders + formats).filter { it.videos.isNotEmpty() }
    }
}
