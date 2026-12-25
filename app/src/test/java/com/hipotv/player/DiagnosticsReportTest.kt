package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportTest {
    private fun input(lines: List<String> = emptyList(), scan: ScanStats? = null, videos: Int? = 12) =
        DiagnosticsReport.Input(
            appVersion = "0.9.8", appCode = 19, device = "Acme TV Box", androidSdk = 30,
            sessionId = "abc12", decoder = "", videoCount = videos, scan = scan,
            settings = listOf("Watched after" to "90 %"), playbackLines = lines,
        )

    @Test fun reportStatesVersionDeviceAndSettings() {
        val text = DiagnosticsReport.build(input())
        assertTrue(text.contains("App: 0.9.8 (19)"))
        assertTrue(text.contains("Acme TV Box, Android API 30"))
        assertTrue(text.contains("Watched after: 90 %"))
        assertTrue(text.contains("Library: 12 videos"))
        assertTrue(text.contains("Video decoder: none used yet"))
    }

    @Test fun playbackLinesAreRedacted() {
        val text = DiagnosticsReport.build(
            input(listOf("pla player firstFrame media=primary|Movies/My Private Film.mp4 pos=1200", "ui x uri=content://media/external/video/42")),
        )
        assertFalse(text.contains("Private"))
        assertFalse(text.contains("Movies"))
        assertFalse(text.contains("media/external"))
        assertTrue(text.contains("pos=1200"))
    }

    @Test fun onlyTheNewestPlaybackLinesAreKept() {
        val max = DiagnosticsReport.MAX_PLAYBACK_LINES
        val lines = (1..max + 40).map { "line$it" }
        val text = DiagnosticsReport.build(input(lines))
        assertFalse(text.contains("  line40\n"))
        assertTrue(text.contains("  line41\n"))
        assertTrue(text.contains("  line${max + 40}\n"))
        assertTrue(text.contains("(newest last, $max lines)"))
    }

    @Test fun missingScanAndLibraryAreSaidPlainly() {
        val text = DiagnosticsReport.build(input(scan = null, videos = null))
        assertTrue(text.contains("Last scan: none since the app opened"))
        assertTrue(text.contains("Library: not loaded"))
        assertTrue(text.contains("nothing recorded yet"))
    }

    @Test fun scanNumbersAreListed() {
        val text = DiagnosticsReport.build(input(scan = ScanStats(examined = 50, newVideos = 3, valid = 40, unreadable = 2, elapsedMs = 900)))
        assertTrue(text.contains("examined 50"))
        assertTrue(text.contains("new 3"))
        assertTrue(text.contains("unreadable 2"))
        assertTrue(text.contains("took 900 ms"))
        assertEquals(1, Regex("Last scan:").findAll(text).count())
    }
}
