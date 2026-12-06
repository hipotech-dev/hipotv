package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class HeroAndSearchTest {
    private fun video(
        name: String,
        position: Long = 0,
        lastPlayed: Long = 0,
        watched: Boolean = false,
        dateAdded: Long = 1,
        width: Int = 0,
        height: Int = 0,
    ) = Video(
        id = name, name = name, uri = "content://$name", volume = Rules.INTERNAL, folder = "Movies",
        size = 1, duration = 600_000, dateAdded = dateAdded, position = position, lastPlayed = lastPlayed,
        watched = watched, width = width, height = height,
    )

    @Test fun heroIsNullForEmptyLibrary() {
        assertNull(Library.heroPick(emptyList(), Random(1)))
    }

    @Test fun heroPrefersTheLastPlayedUnfinishedVideo() {
        val all = listOf(
            video("old.mp4", position = 60_000, lastPlayed = 10),
            video("recent.mp4", position = 90_000, lastPlayed = 20),
        )
        val pick = Library.heroPick(all, Random(1))!!
        assertEquals("recent.mp4", pick.video.name)
        assertEquals(HeroReason.RESUME, pick.reason)
    }

    @Test fun heroSkipsAFinishedVideoForAnUnfinishedOne() {
        val all = listOf(
            video("done.mp4", lastPlayed = 30, watched = true),
            video("half.mp4", position = 60_000, lastPlayed = 20),
        )
        assertEquals("half.mp4", Library.heroPick(all, Random(1))!!.video.name)
    }

    @Test fun heroFallsBackToNewestUnplayedThenRandom() {
        val fresh = listOf(video("a.mp4", dateAdded = 1), video("b.mp4", dateAdded = 5))
        val pick = Library.heroPick(fresh, Random(1))!!
        assertEquals("b.mp4", pick.video.name)
        assertEquals(HeroReason.NEW, pick.reason)

        val seen = listOf(video("x.mp4", lastPlayed = 1, watched = true), video("y.mp4", lastPlayed = 2, watched = true))
        val random = Library.heroPick(seen, Random(1))!!
        assertEquals(HeroReason.RECOMMENDED, random.reason)
        // The same seed gives the same pick, so the banner does not change on every redraw.
        assertEquals(random.video.name, Library.heroPick(seen, Random(1))!!.video.name)
    }

    @Test fun featuredLeavesOutStartedAndWatchedVideos() {
        val all = listOf(video("new.mp4"), video("started.mp4", position = 5_000), video("done.mp4", watched = true))
        assertEquals(listOf("new.mp4"), Library.featured(all, Random(3)).map { it.name })
    }

    @Test fun suggestionsListPrefixMatchesFirst() {
        val all = listOf(video("The Matrix.mp4"), video("Matrix Reloaded.mp4"), video("Alien.mp4"))
        assertEquals(listOf("Matrix Reloaded", "The Matrix"), Library.suggestions(all, "matr"))
        assertTrue(Library.suggestions(all, "m").isEmpty())
    }

    @Test fun searchFindsQualityLabels() {
        val all = listOf(video("a.mp4", width = 1920, height = 1080), video("b.mp4", width = 1280, height = 720))
        assertEquals(listOf("a.mp4"), Library.search(all, "1080p").map { it.name })
    }

    @Test fun resolutionLabels() {
        assertEquals("", Rules.resolutionLabel(0, 0))
        assertEquals("4K", Rules.resolutionLabel(3840, 2160))
        assertEquals("1080p", Rules.resolutionLabel(1920, 1080))
        assertEquals("720p", Rules.resolutionLabel(1280, 720))
        assertEquals("480p", Rules.resolutionLabel(854, 480))
    }

    @Test fun previewStartsMidwayOrWhereTheViewerLeftOff() {
        val clip = 12_000L
        assertEquals(300_000L, Rules.previewClipStart(0, 600_000, clip))
        assertEquals(100_000L, Rules.previewClipStart(100_000, 600_000, clip))
        // Near the end the clip is pulled back so a whole clip fits.
        assertEquals(588_000L, Rules.previewClipStart(599_000, 600_000, clip))
        // A short video starts at zero rather than past its end.
        assertEquals(0L, Rules.previewClipStart(0, 8_000, clip))
        assertNotEquals(-1L, Rules.previewClipStart(0, 0, clip))
    }

    @Test fun searchHistoryKeepsNewestFirstWithoutRepeats() {
        var h = emptyList<String>()
        h = Rules.historyAdded(h, "matrix")
        h = Rules.historyAdded(h, "alien")
        h = Rules.historyAdded(h, "MATRIX")
        assertEquals(listOf("MATRIX", "alien"), h)
        assertEquals(h, Rules.historyAdded(h, " a "))
        assertEquals(Rules.HISTORY_MAX, (1..20).fold(emptyList<String>()) { acc, i -> Rules.historyAdded(acc, "query $i") }.size)
    }

    @Test fun optionCyclingWraps() {
        assertEquals(1, Rules.nextIndex(0, 4))
        assertEquals(0, Rules.nextIndex(3, 4))
        assertEquals(0, Rules.nextIndex(0, 0))
    }
}
