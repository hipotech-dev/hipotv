package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The derived view must be exactly what the screens used to compute for themselves. */
class LibraryViewTest {
    private fun video(
        name: String,
        volume: String = Rules.INTERNAL,
        position: Long = 0,
        lastPlayed: Long = 0,
        favorite: Boolean = false,
        available: Boolean = true,
        validation: Int = Validation.VALID.code,
        dateAdded: Long = 1,
    ) = Video(
        id = name, name = name, uri = "content://$name", volume = volume, folder = "Movies", size = 1,
        duration = 600_000, dateAdded = dateAdded, position = position, lastPlayed = lastPlayed,
        favorite = favorite, available = available, validation = validation,
    )

    private val rows = listOf(
        video("a.mp4", position = 5_000, lastPlayed = 30, favorite = true),
        video("b.mkv", volume = "usb-1", lastPlayed = 20, dateAdded = 9),
        video("c.mp4", position = 7_000, lastPlayed = 10),
        video("gone.mp4", available = false, favorite = true),
        video("config.mts", validation = Validation.NOT_VIDEO.code),
    )

    @Test fun onlyAvailableUsableVideosAreShown() {
        val view = LibraryView.build(rows)
        assertEquals(listOf("a.mp4", "b.mkv", "c.mp4"), view.all.map { it.id })
        assertTrue("gone.mp4" !in view.byId && "config.mts" !in view.byId)
    }

    @Test fun listsMatchTheLibraryFunctions() {
        val view = LibraryView.build(rows)
        val all = Library.active(rows)
        assertEquals(Library.continueWatching(all), view.continueWatching)
        assertEquals(Library.history(all), view.history)
        assertEquals(Library.recentlyAdded(all), view.recentlyAdded)
        assertEquals(Library.favorites(all), view.favorites)
        assertEquals(Library.internal(all), view.internal)
        assertEquals(Library.external(all), view.external)
        assertEquals(Library.playlists(all).map { it.title }, view.playlists.map { it.title })
    }

    @Test fun continueWatchingAndHistoryAreNewestFirst() {
        val view = LibraryView.build(rows)
        assertEquals(listOf("a.mp4", "c.mp4"), view.continueWatching.map { it.id })
        assertEquals(listOf("a.mp4", "b.mkv", "c.mp4"), view.history.map { it.id })
    }

    @Test fun storageSplit() {
        val view = LibraryView.build(rows)
        assertEquals(listOf("b.mkv"), view.external.map { it.id })
        assertEquals(listOf("a.mp4", "c.mp4"), view.internal.map { it.id })
    }

    @Test fun byIdFindsTheLiveRecord() {
        val view = LibraryView.build(rows)
        assertEquals(true, view.byId.getValue("a.mp4").favorite)
    }

    @Test fun emptyLibraryIsSafe() {
        val view = LibraryView.build(emptyList())
        assertTrue(view.all.isEmpty() && view.byId.isEmpty() && view.playlists.isEmpty())
        assertTrue(LibraryView.EMPTY.all.isEmpty())
    }

    @Test fun databaseOrderIsKeptSoTheDefaultNameSortIsNearlyFree() {
        val ordered = listOf(video("a.mp4"), video("B.mp4"), video("c.mp4"))
        assertEquals(ordered.map { it.id }, LibraryView.build(ordered).all.map { it.id })
    }

    @Test fun aLargeLibraryBuildsQuickly() {
        val big = (1..10_000).map { video("v%05d.mp4".format(it), lastPlayed = (it % 7).toLong(), dateAdded = it.toLong()) }
        val start = System.nanoTime()
        val view = LibraryView.build(big)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertEquals(10_000, view.all.size)
        // A generous ceiling, not a benchmark: it catches an accidental quadratic step, not a slow machine.
        assertTrue("took $ms ms", ms < 5_000)
    }
}
