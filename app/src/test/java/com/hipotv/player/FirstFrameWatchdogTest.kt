package com.hipotv.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sound without a picture. The decoder and surface behaviour behind it can only be verified on a device. */
class FirstFrameWatchdogTest {
    private val limit = FirstFrameWatchdog.LIMIT_MS

    @Test fun reportsMissingPictureOnlyAfterTheLimit() {
        val w = FirstFrameWatchdog()
        assertFalse(w.missing("v1", true, null, 0))
        assertFalse(w.missing("v1", true, null, limit - 1))
        assertTrue(w.missing("v1", true, null, limit))
    }

    @Test fun aRenderedFrameClearsIt() {
        val w = FirstFrameWatchdog()
        w.missing("v1", true, null, 0)
        assertTrue(w.missing("v1", true, null, limit + 10))
        assertFalse(w.missing("v1", true, "v1", limit + 20))
    }

    @Test fun aFrameFromAnotherVideoDoesNotCount() {
        val w = FirstFrameWatchdog()
        w.missing("v2", true, "v1", 0)
        assertTrue(w.missing("v2", true, "v1", limit))
    }

    @Test fun noSurfaceMeansNoClock() {
        // Playing in the background draws nothing and is not a fault.
        val w = FirstFrameWatchdog()
        assertFalse(w.missing("v1", false, null, 0))
        assertFalse(w.missing("v1", false, null, limit * 10))
        // When the surface returns the clock starts from zero, not from the background time.
        assertFalse(w.missing("v1", true, null, limit * 10 + 1))
        assertFalse(w.missing("v1", true, null, limit * 10 + limit - 1))
        assertTrue(w.missing("v1", true, null, limit * 11 + 1))
    }

    @Test fun pausingStopsAndRestartsTheClock() {
        val w = FirstFrameWatchdog()
        w.missing("v1", true, null, 0)
        w.missing("v1", false, null, limit - 100)
        assertFalse(w.missing("v1", true, null, limit + 100))
    }

    @Test fun anotherVideoStartsItsOwnClock() {
        val w = FirstFrameWatchdog()
        w.missing("v1", true, null, 0)
        assertFalse(w.missing("v2", true, null, limit + 1))
        assertTrue(w.missing("v2", true, null, limit * 2 + 2))
    }

    @Test fun nothingLoadedIsNeverMissing() {
        val w = FirstFrameWatchdog()
        assertFalse(w.missing(null, true, null, limit * 3))
        assertFalse(w.missing("", true, null, limit * 3))
    }

    @Test fun resetForgetsEverything() {
        val w = FirstFrameWatchdog()
        w.missing("v1", true, null, 0)
        w.reset()
        assertFalse(w.missing("v1", true, null, limit + 1))
    }

    // ---- what the screens show ----

    private fun playing() = PlaybackState.from(
        PlayerSnapshot("v1", count = 1, playWhenReady = true, playbackState = Player.STATE_READY, hasVideoTrack = true, videoSelected = true),
    )

    @Test fun aMissingPictureIsNotShownAsHealthyPlayback() {
        val s = playing().copy(pictureMissing = true)
        assertFalse("the button offers play, which restarts the video", s.showsPlaying)
        assertNotNull(s.problem)
        assertTrue(s.problem!!.contains("picture"))
        assertEquals(PlaybackPhase.PLAYING, s.phase)
    }

    @Test fun healthyPlaybackHasNoProblem() {
        val s = playing()
        assertTrue(s.showsPlaying)
        assertEquals(null, s.problem)
    }

    @Test fun anUndecodablePictureKeepsItsOwnMessage() {
        val s = PlaybackState.from(
            PlayerSnapshot("v1", count = 1, playWhenReady = true, playbackState = Player.STATE_READY, hasVideoTrack = true, videoSelected = false),
        ).copy(pictureMissing = true)
        assertTrue(s.problem!!.contains("cannot decode"))
    }

    @Test fun aFileWithNoPictureTrackIsReported() {
        val s = PlaybackState.from(
            PlayerSnapshot("v1", count = 1, playWhenReady = true, playbackState = Player.STATE_READY, hasVideoTrack = false, videoSelected = false),
        ).copy(pipeline = VideoPipelineState.NO_VIDEO_TRACK)
        assertTrue(s.noPictureTrack)
        assertTrue(s.problem!!.contains("No picture"))
    }

    @Test fun intendedAudioOnlyIsNotAProblem() {
        val s = playing().copy(hasVideoTrack = false, videoSelected = false, pipeline = VideoPipelineState.AUDIO_ONLY_INTENDED)
        assertEquals(null, s.problem)
    }
}
