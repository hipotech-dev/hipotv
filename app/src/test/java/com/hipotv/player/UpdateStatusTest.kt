package com.hipotv.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateStatusTest {
    private val u = AvailableUpdate(10, "0.8.0", "", "2026-12-06T10:00:00Z", "https://github.com/a/b/releases/download/v/x.apk", "x.apk", 50L * 1024 * 1024, "a".repeat(64))
    private val file = File("x.apk")

    private fun line(s: UpdateState) = UpdateStatus.describe(s)

    @Test fun everyStateHasWordsAndATone() {
        val states = listOf(
            UpdateState.Idle, UpdateState.Checking, UpdateState.UpToDate(1), UpdateState.CheckFailed(UpdateError.OFFLINE),
            UpdateState.Available(u), UpdateState.Downloading(u, 10, 100), UpdateState.Verifying(u), UpdateState.Ready(u, file),
            UpdateState.NeedsAuthorization(u, file), UpdateState.Installing(u, file),
            UpdateState.DownloadFailed(u, UpdateError.STORAGE), UpdateState.VerificationFailed(u, UpdateError.SIGNATURE),
        )
        for (s in states) {
            val l = line(s)
            assertTrue(s.toString(), l.title.isNotBlank() && l.summary.isNotBlank())
        }
        assertEquals(Tone.GOOD, line(UpdateState.UpToDate(1)).tone)
        assertEquals(Tone.BAD, line(UpdateState.VerificationFailed(u, UpdateError.CHECKSUM)).tone)
    }

    @Test fun downloadShowsProgress() {
        val l = line(UpdateState.Downloading(u, 25L * 1024 * 1024, 50L * 1024 * 1024))
        assertEquals("50%", l.value)
        assertEquals(0.5f, l.progress!!, 0.001f)
        assertEquals("25.0 MB of 50.0 MB", l.summary)
        assertNull(line(UpdateState.Available(u)).progress)
    }

    @Test fun availableNamesTheVersionAndSize() {
        val l = line(UpdateState.Available(u))
        assertEquals("0.8.0", l.value)
        assertTrue(l.summary.contains("50.0 MB"))
    }

    @Test fun cancelledInstallExplainsWhyItIsStillReady() {
        assertEquals(UpdateError.CANCELLED.userMessage, line(UpdateState.Ready(u, file, UpdateError.CANCELLED)).summary)
    }

    @Test fun stateExposesItsUpdate() {
        assertNull(UpdateState.Idle.update)
        assertNull(UpdateState.UpToDate(1).update)
        assertNotNull(UpdateState.Installing(u, file).update)
        assertEquals(10L, UpdateState.DownloadFailed(u, UpdateError.DOWNLOAD).update!!.versionCode)
    }

    @Test fun lastCheckedWording() {
        val now = 1_800_000_000_000L
        assertEquals("Never", UpdateFormat.checked(now, 0))
        assertEquals("Just now", UpdateFormat.checked(now, now - 20_000))
        assertEquals("1 minute ago", UpdateFormat.checked(now, now - 60_000))
        assertEquals("5 minutes ago", UpdateFormat.checked(now, now - 5 * 60_000))
        assertEquals("1 hour ago", UpdateFormat.checked(now, now - 60 * 60_000))
        assertEquals("3 hours ago", UpdateFormat.checked(now, now - 3 * 60 * 60_000))
    }

    @Test fun oldCheckShowsADate() {
        val jan15 = 1_736_899_200_000L // 2025-01-15T00:00:00Z
        assertEquals("15 Jan 2025", UpdateFormat.checked(jan15 + 5 * 86_400_000L, jan15))
    }
}
