package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailCacheTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(name: String, ageMs: Long, now: Long): java.io.File =
        folder.newFile(name).also { it.setLastModified(now - ageMs) }

    @Test fun onlyOldPartFilesAreStale() {
        val now = 10_000_000L
        val old = file("a.jpg.1.part", ThumbnailCache.STALE_PART_MS + 60_000, now)
        val recent = file("b.jpg.2.part", 5_000, now)
        val picture = file("c.jpg", ThumbnailCache.STALE_PART_MS * 10, now)
        val stale = ThumbnailCache.stalePartFiles(listOf(old, recent, picture), now)
        assertEquals(listOf(old), stale)
        assertTrue("a finished picture is never treated as a leftover", picture !in stale)
    }

    @Test fun partDetection() {
        assertTrue(ThumbnailCache.isPart(java.io.File("x.jpg.123.part")))
        assertFalse(ThumbnailCache.isPart(java.io.File("x.jpg")))
    }
}
