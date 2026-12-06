package com.hipotv.player

import kotlin.random.Random

/** Automatic playlists, derived from the library. Pure functions so they can be unit tested. */
data class AutoPlaylist(val title: String, val videos: List<Video>)

/** Why the home banner features a video. */
enum class HeroReason { RESUME, LAST_PLAYED, NEW, RECOMMENDED }

data class HeroPick(val video: Video, val reason: HeroReason)

/**
 * Everything the screens derive from the stored rows, computed once per database change instead of once per
 * screen per recomposition. Built on a background dispatcher by [MainViewModel.library]; the screens only read it.
 * Not a data class on purpose: comparing two of these would walk every list, and a new one is always a change.
 */
class LibraryView(
    /** Available, usable videos in database order (name, case-insensitive). */
    val all: List<Video>,
    val byId: Map<String, Video>,
    val continueWatching: List<Video>,
    val history: List<Video>,
    val recentlyAdded: List<Video>,
    val favorites: List<Video>,
    val internal: List<Video>,
    val external: List<Video>,
    val playlists: List<AutoPlaylist>,
) {
    companion object {
        val EMPTY = build(emptyList())

        /** [stored] is every row, including unavailable and rejected ones. */
        fun build(stored: List<Video>): LibraryView {
            val all = Library.active(stored)
            return LibraryView(
                all = all,
                byId = all.associateBy { it.id },
                continueWatching = Library.continueWatching(all),
                history = Library.history(all),
                recentlyAdded = Library.recentlyAdded(all),
                favorites = Library.favorites(all),
                internal = Library.internal(all),
                external = Library.external(all),
                playlists = Library.playlists(all),
            )
        }
    }
}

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

    /** Matches the file name, folder, extension and what the scan learned about the file. */
    fun search(v: List<Video>, query: String): List<Video> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return v.filter {
            it.name.contains(q, true) || it.folder.contains(q, true) ||
                it.container.contains(q, true) || it.videoCodec.contains(q, true) ||
                Rules.resolutionLabel(it.width, it.height).equals(q, true)
        }
    }

    /** Titles to offer while typing: names that start with the text first, then names that contain it. */
    fun suggestions(v: List<Video>, query: String, limit: Int = 6): List<String> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val titles = v.map { it.name.substringBeforeLast('.') }.distinct()
        val starts = titles.filter { it.startsWith(q, true) }.sortedBy { it.lowercase() }
        val contains = titles.filter { !it.startsWith(q, true) && it.contains(q, true) }.sortedBy { it.lowercase() }
        return (starts + contains).filter { !it.equals(q, true) }.take(limit)
    }

    /**
     * What the home banner features: the video played last if it was left unfinished; otherwise the
     * most recent unfinished one; otherwise the newest video never played; otherwise a random pick.
     * A video that was watched to the end is never put forward as something to continue.
     */
    fun heroPick(v: List<Video>, random: Random): HeroPick? {
        if (v.isEmpty()) return null
        val last = history(v).firstOrNull()
        if (last != null && !last.watched) {
            return HeroPick(last, if (last.position > 0) HeroReason.RESUME else HeroReason.LAST_PLAYED)
        }
        continueWatching(v).firstOrNull { !it.watched }?.let { return HeroPick(it, HeroReason.RESUME) }
        recentlyAdded(v).firstOrNull { !it.watched && it.lastPlayed == 0L }?.let { return HeroPick(it, HeroReason.NEW) }
        val pool = v.filter { !it.watched }.ifEmpty { v }
        return HeroPick(pool[random.nextInt(pool.size)], HeroReason.RECOMMENDED)
    }

    /** "Featured For You": videos not started yet, in an order that is shuffled once per session. */
    fun featured(v: List<Video>, random: Random, limit: Int = 15): List<Video> =
        v.filter { !it.watched && it.position == 0L }.shuffled(random).take(limit)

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
