package com.hipotv.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    @Test fun recognisesVideoExtensions() {
        assertTrue(Rules.isVideo("Movie.MKV"))
        assertFalse(Rules.isVideo("photo.jpg"))
        assertFalse(Rules.isVideo("mp4"))
    }

    @Test fun idIsStableAcrossVolumeCase() {
        assertEquals(Rules.videoId("ABCD-1234", "/a/b.mp4"), Rules.videoId("abcd-1234", "a/b.mp4"))
    }

    @Test fun resumeRules() {
        assertEquals(0L, Rules.resumePosition(2_000, 100_000))
        assertEquals(50_000L, Rules.resumePosition(50_000, 100_000))
        assertEquals(0L, Rules.resumePosition(95_000, 100_000))
        assertTrue(Rules.isWatched(90_000, 100_000))
        assertFalse(Rules.isWatched(10, 0))
    }

    @Test fun seekStaysInsideTheVideo() {
        assertEquals(0L, Rules.seekTarget(5_000, -10_000, 100_000))
        assertEquals(100_000L, Rules.seekTarget(95_000, 10_000, 100_000))
        assertEquals(15_000L, Rules.seekTarget(5_000, 10_000, 0))
    }

    @Test fun renameKeepsExtensionAndRejectsPaths() {
        assertEquals("New.mp4", Rules.renamed("old.mp4", " New "))
        assertEquals("New.MP4", Rules.renamed("old.mp4", "New.MP4"))
        assertEquals(null, Rules.renamed("old.mp4", "a/b"))
        assertEquals(null, Rules.renamed("old.mp4", "  "))
    }

    @Test fun reorderMovesOneItem() {
        assertEquals(listOf(2, 1, 3), Rules.moved(listOf(1, 2, 3), 1, -1))
        assertEquals(listOf(1, 2, 3), Rules.moved(listOf(1, 2, 3), 2, 1))
    }

    @Test fun thumbnailAvoidsTheOpeningFrame() {
        assertEquals(60_000L, Rules.thumbnailMs(120_000))
        assertEquals(15_000L, Rules.thumbnailMs(0))
    }

    @Test fun thumbnailKeyChangesWithTheFile() {
        val key = Rules.thumbnailKey("primary|a.mp4", 10)
        assertEquals(key, Rules.thumbnailKey("primary|a.mp4", 10))
        assertTrue(key != Rules.thumbnailKey("primary|a.mp4", 11))
        assertEquals(32, key.length)
    }

    @Test fun cacheKeepsTheNewestPictures() {
        val files = (1..3).map { n ->
            File.createTempFile("thumb", ".jpg").apply {
                writeText("1234")
                setLastModified(n * 100_000L)
                deleteOnExit()
            }
        }
        assertEquals(listOf(files[0]), Rules.cacheExcess(files, 8))
        assertEquals(emptyList<File>(), Rules.cacheExcess(files, 12))
    }

    @Test fun formatsDuration() {
        assertEquals("1:05", Rules.formatDuration(65_000))
        assertEquals("1:00:01", Rules.formatDuration(3_601_000))
    }
}

class RulesCandidateTest {
    @Test fun nameOnlyCheckStaysPermissiveForRealVideoExtensions() {
        listOf("a.mp4", "a.MKV", "a.mts", "a.m2ts", "a.ts", "a.3gp", "a.ogv").forEach { assertTrue(it, Rules.isVideo(it)) }
        listOf("a.txt", "a.json", "a.md", "a.js", "a.pdf", "a.srt", "a.mp4.txt").forEach { assertFalse(it, Rules.isVideo(it)) }
    }
}
