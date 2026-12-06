package com.hipotv.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Loading, reconnect and broken-picture states. A screen must never show stale Loading or a silent audio-only "playing". */
class PlaybackProblemTest {
    private fun snap(
        state: Int = Player.STATE_READY,
        playWhenReady: Boolean = true,
        error: String? = null,
        hasVideo: Boolean = true,
        selected: Boolean = true,
    ) = PlayerSnapshot(
        mediaId = "v1", title = "Movie", count = 1, playWhenReady = playWhenReady, playbackState = state,
        positionMs = 42_000, durationMs = 600_000, error = error, hasVideoTrack = hasVideo, videoSelected = selected,
    )

    @Test fun healthyPlaybackHasNoProblem() {
        assertNull(PlaybackState.from(snap()).problem)
    }

    @Test fun loadingIsShownOnlyBeforeTheTimeLimit() {
        val buffering = PlaybackState.from(snap(state = Player.STATE_BUFFERING))
        assertTrue(buffering.loading)
        assertNull(buffering.problem)
        val stalled = buffering.copy(loadingStalled = true)
        assertFalse("after the limit Loading is replaced by a retry message", stalled.loading)
        assertTrue(stalled.problem!!.contains("try again"))
    }

    @Test fun playbackThatHasStartedIsNeverLoading() {
        val s = PlaybackState.from(snap(state = Player.STATE_READY))
        assertFalse(s.loading)
        assertFalse(s.copy(loadingStalled = true).loading)
    }

    @Test fun aVideoWithoutADecodedPictureIsAnErrorNotAPlayingVideo() {
        val s = PlaybackState.from(snap(hasVideo = true, selected = false))
        assertTrue(s.audioOnlyFallback)
        assertTrue(s.problem!!.contains("cannot decode the picture"))
    }

    @Test fun aPlayerErrorIsReportedWithItsCode() {
        val s = PlaybackState.from(snap(error = "ERROR_CODE_DECODING_FAILED"))
        assertTrue(s.problem!!.contains("ERROR_CODE_DECODING_FAILED"))
        assertFalse(s.loading)
    }

    @Test fun aDroppedConnectionKeepsWhatTheScreenKnewAndSaysItIsReconnecting() {
        val live = PlaybackState.from(snap())
        val dropped = live.copy(connection = Connection.DISCONNECTED)
        assertTrue("valid playback information is kept", dropped.active)
        assertEquals("Movie", dropped.title)
        assertEquals(42_000, dropped.position)
        assertEquals("Reconnecting to the player...", dropped.problem)
    }

    @Test fun anExistingSessionIsNotMistakenForAnUninitialisedPlayer() {
        // Connected to a session that is already playing: the screen shows it, with its position.
        val s = PlaybackState.from(snap()).copy(connection = Connection.CONNECTED)
        assertTrue(s.active)
        assertTrue(s.playing)
        assertEquals(42_000, s.position)
    }

    @Test fun aFailedConnectionWithNothingLoadedIsAnExplicitError() {
        val s = PlaybackState().copy(connection = Connection.FAILED)
        assertEquals("Cannot reach the player. Please try again.", s.problem)
    }

    @Test fun anIdleManagerWithNothingPlayingHasNoProblem() {
        assertNull(PlaybackState().copy(connection = Connection.DISCONNECTED).problem)
    }
}
