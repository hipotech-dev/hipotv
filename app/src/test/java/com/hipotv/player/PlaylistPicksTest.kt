package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistPicksTest {
    private fun video(id: String, name: String, folder: String = "Movies", volume: String = Rules.INTERNAL, available: Boolean = true) =
        Video(
            id = id, name = name, uri = "content://$id", volume = volume, folder = folder,
            size = 1, duration = 1, dateAdded = 1, available = available,
        )

    private val library = listOf(
        video("1", "b.mkv"),
        video("2", "a.mp4"),
        video("3", "c.mp4", folder = "Music Videos"),
        video("4", "d.mp4", folder = "Clips", volume = "1234-abcd"),
        video("5", "gone.mp4", available = false),
    )

    @Test fun foldersGroupByVolumeAndFolderSortedByLabel() {
        val folders = PlaylistPicks.folders(library)
        assertEquals(listOf("1234-ABCD/Clips", "Internal/Movies", "Internal/Music Videos"), folders.map { it.label })
    }

    @Test fun videosInAFolderAreSortedByName() {
        val movies = PlaylistPicks.folders(library).first { it.label == "Internal/Movies" }
        assertEquals(listOf("a.mp4", "b.mkv"), movies.videos.map { it.name })
    }

    @Test fun unavailableVideosAreNotOffered() {
        assertTrue(PlaylistPicks.folders(library).flatMap { it.videos }.none { it.id == "5" })
        assertTrue(PlaylistPicks.search(library, "gone").isEmpty())
    }

    @Test fun searchFindsByNameAndSortsByName() {
        assertEquals(listOf("a.mp4", "c.mp4", "d.mp4"), PlaylistPicks.search(library, "mp4").map { it.name })
    }

    @Test fun blankSearchOffersNothing() {
        assertTrue(PlaylistPicks.search(library, "  ").isEmpty())
    }

    @Test fun searchIsLimited() {
        val many = (1..500).map { video("v$it", "clip$it.mp4") }
        assertEquals(PlaylistPicks.MAX_RESULTS, PlaylistPicks.search(many, "clip").size)
    }

    @Test fun missingSkipsWhatIsAlreadyInThePlaylistAndKeepsOrder() {
        val movies = PlaylistPicks.folders(library).first { it.label == "Internal/Movies" }.videos
        assertEquals(listOf("2"), PlaylistPicks.missing(movies, setOf("1")).map { it.id })
        assertTrue(PlaylistPicks.missing(movies, setOf("1", "2")).isEmpty())
    }
}
