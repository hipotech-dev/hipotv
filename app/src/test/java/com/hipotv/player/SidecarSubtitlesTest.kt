package com.hipotv.player

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarSubtitlesTest {
    private fun find(video: String, vararg siblings: String) =
        SidecarSubtitles.find(video, siblings.toList(), Locale.ENGLISH)

    @Test fun plainSrtMatchesTheVideoName() {
        val r = find("Movie.mkv", "Movie.mkv", "Movie.srt", "Other.srt")
        assertEquals(1, r.size)
        assertEquals("Movie.srt", r[0].fileName)
        assertEquals("application/x-subrip", r[0].mime)
        assertNull(r[0].language)
        assertEquals("External", r[0].label)
    }

    @Test fun languageTagIsRead() {
        val r = find("Movie.mkv", "Movie.en.srt", "Movie.fr.vtt")
        assertEquals(listOf("en", "fr"), r.map { it.language })
        assertEquals("English", r[0].label)
        assertEquals("text/vtt", r[1].mime)
    }

    @Test fun forcedAndSdhFlagsAreRead() {
        val r = find("Movie.mkv", "Movie.en.forced.srt", "Movie.en.sdh.srt")
        val forced = r.first { it.forced }
        val sdh = r.first { it.sdh }
        assertEquals("English (forced)", forced.label)
        assertEquals("English (SDH)", sdh.label)
        assertFalse(forced.sdh)
        assertFalse(sdh.forced)
    }

    @Test fun matchingIgnoresCase() {
        assertEquals(1, find("Movie.MKV", "movie.EN.SRT").size)
    }

    @Test fun assAndSsaUseTheSsaType() {
        val r = find("Movie.mp4", "Movie.ass", "Movie.en.ssa")
        assertTrue(r.all { it.mime == "text/x-ssa" })
    }

    @Test fun otherFilesAndOtherVideosAreIgnored() {
        val r = find("Movie.mkv", "Movie.nfo", "Movie.jpg", "Movie 2.srt", "Movie2.srt", "._Movie.srt", "Movie")
        assertTrue(r.isEmpty())
    }

    @Test fun theVideoItselfIsNeverASubtitle() {
        assertTrue(find("clip.srt", "clip.srt").isEmpty())
    }

    @Test fun unknownTagsBecomeTheLabel() {
        val r = find("Movie.mkv", "Movie.Commentary.srt")
        assertEquals("Commentary", r[0].label)
        assertNull(r[0].language)
    }

    @Test fun sameLabelGetsANumber() {
        val r = find("Movie.mkv", "Movie.en.srt", "Movie.en.vtt")
        assertEquals(listOf("English", "English 2"), r.map { it.label })
    }

    @Test fun nameWithDotsKeepsItsBase() {
        val r = find("Show.S01E02.mkv", "Show.S01E02.en.srt", "Show.S01E03.en.srt")
        assertEquals(1, r.size)
        assertEquals("Show.S01E02.en.srt", r[0].fileName)
    }

    @Test fun noMoreThanEightPerVideo() {
        val names = (1..12).map { "Movie.l$it.srt" }
        assertTrue(SidecarSubtitles.find("Movie.mkv", names, Locale.ENGLISH).size <= 8)
    }
}
