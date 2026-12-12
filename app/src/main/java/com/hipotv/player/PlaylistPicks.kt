package com.hipotv.player

/**
 * What the "Add videos" picker of a playlist offers: the library by folder, or by search. Plain functions over the
 * library list, so the choices can be tested without a screen.
 */
internal object PlaylistPicks {
    data class Folder(val key: String, val label: String, val videos: List<Video>)

    /** Folders that hold at least one playable-or-known video, by name, with their videos by name. */
    fun folders(all: List<Video>): List<Folder> =
        all.filter { it.available }
            .groupBy { it.volume to it.folder }
            .map { (key, list) ->
                val drive = if (key.first == Rules.INTERNAL) "Internal" else key.first.uppercase()
                Folder("${key.first}|${key.second}", "$drive/${key.second}", list.sortedBy { it.name.lowercase() })
            }
            .sortedBy { it.label.lowercase() }

    /** Search results for the picker, by name, limited so that a one-letter search does not build a huge list. */
    fun search(all: List<Video>, query: String, limit: Int = MAX_RESULTS): List<Video> =
        Library.search(all.filter { it.available }, query).sortedBy { it.name.lowercase() }.take(limit)

    /** The videos of [videos] that are not yet in the playlist, in the same order. */
    fun missing(videos: List<Video>, inPlaylist: Set<String>): List<Video> = videos.filter { it.id !in inPlaylist }

    const val MAX_RESULTS = 200
}
