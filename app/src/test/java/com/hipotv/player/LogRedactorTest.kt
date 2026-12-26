package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogRedactorTest {
    private fun clean(s: String) = LogRedactor.redact(s)

    @Test fun contentAndFileAddressesAreRemoved() {
        val out = clean("source content resolver uri=content://media/external/video/media/42")
        assertFalse(out.contains("media/external"))
        assertTrue(out.startsWith("source content resolver uri=<"))
        assertFalse(clean("x file:///storage/1234-ABCD/Movies/My Film.mp4").contains("Movies"))
    }

    @Test fun libraryIdsWithSpacesAreRemovedUpToTheNextField() {
        val out = clean("firstFrame media=primary|Movies/My Private Film.mp4 pos=1200")
        assertFalse(out.contains("Private"))
        assertFalse(out.contains("Movies"))
        assertTrue(out.endsWith(" pos=1200"))
    }

    @Test fun storagePathsAndDocumentIdsAreRemoved() {
        assertFalse(clean("direct path=/storage/1234-ABCD/Movies/a.mkv").contains("Movies"))
        assertFalse(clean("Skipping unreadable folder 1234-ABCD:Movies/Secret").contains("Secret"))
        assertFalse(clean("folder primary:DCIM/Camera").contains("DCIM"))
    }

    @Test fun theSameInputGivesTheSameCode() {
        val a = clean("media=primary|a/b.mp4")
        val b = clean("media=primary|a/b.mp4")
        assertEquals(a, b)
        assertFalse(a == clean("media=primary|a/c.mp4"))
    }

    @Test fun ordinaryTextIsKept() {
        val s = "state READY pos=1500 decoder=c2.qti.avc.decoder 1920x1080"
        assertEquals(s, clean(s))
    }

    @Test fun releaseFormatKeepsTheErrorKindAndHidesItsPath() {
        val e = java.io.FileNotFoundException("/storage/1234-ABCD/Movies/x.mp4: open failed")
        val out = AppLog.format("Cannot read metadata", e, debug = false)
        assertTrue(out.contains("FileNotFoundException"))
        assertFalse(out.contains("Movies"))
        assertEquals("Cannot read metadata", AppLog.format("Cannot read metadata", e, debug = true))
    }

    @Test fun noPartOfAnAwkwardNameIsLeftBehind() {
        val names = listOf(
            "direct path=/storage/1234-ABCD/Music Videos/Artist - Song (Official Video).mkv",
            "preview focus primary|Movies/Clip (1).mkv pending gen=3",
            "preview begin primary|Movies/Yes, Chef [final]; take.mkv loading gen=3",
            "open primary:Movies/My Film.mp4",
            "failed /storage/emulated/0/My Film.mp4\nnext line",
        )
        for (line in names) {
            val out = LogRedactor.redact(line)
            for (word in listOf("Song", "Video", "mkv", "Chef", "take", "Film")) {
                org.junit.Assert.assertFalse("$word left in $out", out.contains(word))
            }
        }
        org.junit.Assert.assertTrue(LogRedactor.redact("x primary|a b.mkv pending gen=3").endsWith(" gen=3"))
    }

    @Test fun seekPositionsSurviveRedaction() {
        val out = LogRedactor.redact("discontinuity SEEK primary|My Film.mkv@27794 -> primary|My Film.mkv@27000")
        org.junit.Assert.assertFalse(out.contains("Film"))
        org.junit.Assert.assertTrue(out.contains("@27794 -> <"))
        org.junit.Assert.assertTrue(out.endsWith("@27000"))
    }
}
