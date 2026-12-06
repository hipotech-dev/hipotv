package com.hipotv.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPhaseTest {
    private fun snap(
        playWhenReady: Boolean = true,
        state: Int = Player.STATE_READY,
        error: String? = null,
        hasVideo: Boolean = true,
        videoSelected: Boolean = true,
    ) = PlayerSnapshot(
        mediaId = "v1", title = "Movie", count = 1, playWhenReady = playWhenReady, playbackState = state,
        positionMs = 10_000, durationMs = 60_000, error = error, hasVideoTrack = hasVideo, videoSelected = videoSelected,
    )

    @Test fun phasesFollowThePlayer() {
        assertEquals(PlaybackPhase.IDLE, PlaybackState.from(null).phase)
        assertEquals(PlaybackPhase.PLAYING, PlaybackState.from(snap()).phase)
        assertEquals(PlaybackPhase.PAUSED, PlaybackState.from(snap(playWhenReady = false)).phase)
        assertEquals(PlaybackPhase.BUFFERING, PlaybackState.from(snap(state = Player.STATE_BUFFERING)).phase)
        assertEquals(PlaybackPhase.ENDED, PlaybackState.from(snap(state = Player.STATE_ENDED)).phase)
        assertEquals(PlaybackPhase.ERROR, PlaybackState.from(snap(error = "ERROR_CODE_DECODING_FAILED")).phase)
    }

    @Test fun errorWinsOverEverythingElse() {
        assertEquals(PlaybackPhase.ERROR, PlaybackState.from(snap(state = Player.STATE_ENDED, error = "X")).phase)
    }

    @Test fun videoWithNoSelectedVideoTrackIsAudioOnlyFallback() {
        val s = PlaybackState.from(snap(hasVideo = true, videoSelected = false))
        assertTrue(s.audioOnlyFallback)
    }

    @Test fun normalVideoIsNotFlagged() {
        assertFalse(PlaybackState.from(snap()).audioOnlyFallback)
    }

    @Test fun genuineAudioFileIsNotFlagged() {
        assertFalse(PlaybackState.from(snap(hasVideo = false, videoSelected = false)).audioOnlyFallback)
    }

    @Test fun nothingIsFlaggedWhileBufferingOrFailed() {
        assertFalse(PlaybackState.from(snap(hasVideo = true, videoSelected = false, state = Player.STATE_BUFFERING)).audioOnlyFallback)
        assertFalse(PlaybackState.from(snap(hasVideo = true, videoSelected = false, error = "X")).audioOnlyFallback)
    }

    @Test fun inactiveStateIsNeverFlagged() {
        assertFalse(PlaybackState().audioOnlyFallback)
    }
}
