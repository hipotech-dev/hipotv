package com.hipotv.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateTest {
    private fun snap(
        playWhenReady: Boolean = true,
        state: Int = Player.STATE_READY,
        id: String? = "v1",
        error: String? = null,
        pos: Long = 30_000,
        dur: Long = 120_000,
    ) = PlayerSnapshot(
        mediaId = id, title = "Movie", count = if (id == null) 0 else 3, index = 1,
        playWhenReady = playWhenReady, playbackState = state, positionMs = pos, durationMs = dur,
        hasNext = true, hasPrevious = true, error = error,
    )

    @Test fun nothingLoadedMeansInactive() {
        assertFalse(PlaybackState.from(null).active)
        assertFalse(PlaybackState.from(snap(id = null)).active)
    }

    @Test fun pausedAndPlayingTransitions() {
        assertTrue(PlaybackState.from(snap(playWhenReady = true)).playing)
        assertFalse(PlaybackState.from(snap(playWhenReady = false)).playing)
    }

    @Test fun bufferingStillCountsAsPlaying() {
        val s = PlaybackState.from(snap(state = Player.STATE_BUFFERING))
        assertTrue(s.playing && s.buffering)
    }

    @Test fun endedAndIdleAreNotPlaying() {
        val ended = PlaybackState.from(snap(state = Player.STATE_ENDED))
        assertTrue(ended.ended && !ended.playing)
        assertFalse(PlaybackState.from(snap(state = Player.STATE_IDLE)).playing)
    }

    @Test fun anErrorStopsPlayingButKeepsTheVideoLoaded() {
        val s = PlaybackState.from(snap(error = "ERROR_CODE_IO_FILE_NOT_FOUND"))
        assertFalse(s.playing)
        assertTrue("queue and position stay so the viewer can retry", s.active && s.position == 30_000L)
        assertEquals("ERROR_CODE_IO_FILE_NOT_FOUND", s.error)
    }

    @Test fun progressIsClamped() {
        assertEquals(0.25f, PlaybackState.from(snap()).progress, 0.001f)
        assertEquals(0f, PlaybackState.from(snap(dur = 0)).progress, 0f)
        assertEquals(1f, PlaybackState.from(snap(pos = 500_000)).progress, 0f)
    }

    @Test fun bothScreensReadTheSameState() {
        // Full-screen player and mini-player both consume PlaybackState, so one snapshot gives one answer.
        val a = PlaybackState.from(snap())
        val b = PlaybackState.from(snap())
        assertEquals(a, b)
    }

    @Test fun miniPlayerShowsOnlyWhileLoadedAndNotFullScreen() {
        val s = PlaybackState.from(snap())
        assertTrue(s.miniPlayerVisible(fullScreenShown = false))
        assertFalse(s.miniPlayerVisible(fullScreenShown = true))
        assertFalse(PlaybackState().miniPlayerVisible(fullScreenShown = false))
    }

    @Test fun settingsAreCarriedThrough() {
        val s = PlaybackState.from(snap().copy(repeatMode = Player.REPEAT_MODE_ALL, shuffle = true, speed = 1.5f))
        assertEquals(Player.REPEAT_MODE_ALL, s.repeatMode)
        assertTrue(s.shuffle)
        assertEquals(1.5f, s.speed, 0f)
        assertEquals(1, s.index)
        assertEquals(3, s.count)
    }
}

class QueueStoreTest {
    @Test fun roundTripsIdsWithSeparatorsAndSpaces() {
        val q = SavedQueue(listOf("primary|Movies/a b.mp4", "abcd-1234|TV/Show: S01/e 1%.mkv", "x|y\u00e9.mp4"), 1, 42_000)
        assertEquals(q, QueueStore.decode(QueueStore.encode(q)))
    }

    @Test fun damagedDataIsRejectedWithoutThrowing() {
        listOf(null, "", "garbage", "1\n2", "x\n5\nid", "0\nx\nid", "5\n0\nid", "0\n-1\nid", "0\n0\n%ZZ", "0\n0\n\nid")
            .forEach { assertNull(it, QueueStore.decode(it)) }
    }

    @Test fun queueOrderAndIndexSurvive() {
        val q = SavedQueue((1..50).map { "v$it" }, 37, 5_000)
        val back = QueueStore.decode(QueueStore.encode(q))!!
        assertEquals(q.ids, back.ids)
        assertEquals(37, back.index)
    }
}

class ProgressPersistenceTest {
    @Test fun skippingPastAVideoKeepsWhereTheViewerWas() {
        assertNull(Rules.progressUpdate(2_000, 100_000))
    }

    @Test fun midVideoPositionIsStored() {
        assertEquals(Rules.ProgressUpdate(50_000, false), Rules.progressUpdate(50_000, 100_000))
    }

    @Test fun finishedVideoRestartsAndIsMarkedWatched() {
        assertEquals(Rules.ProgressUpdate(0, true), Rules.progressUpdate(95_000, 100_000))
    }

    @Test fun unknownDurationStoresPositionAfterFiveSeconds() {
        assertEquals(Rules.ProgressUpdate(60_000, false), Rules.progressUpdate(60_000, 0))
        assertNull(Rules.progressUpdate(1_000, 0))
    }

    // ---- one rule for the play/pause button on every screen ----

    @Test fun showsPlayingOnlyWhenPlayingAndNotStalled() {
        assertTrue(PlaybackState.from(snap()).showsPlaying)
        assertFalse(PlaybackState.from(snap(playWhenReady = false)).showsPlaying)
        assertFalse(PlaybackState.from(snap(state = Player.STATE_ENDED)).showsPlaying)
        assertFalse(PlaybackState.from(snap(state = Player.STATE_IDLE)).showsPlaying)
        assertFalse("an error is never shown as playing", PlaybackState.from(snap(error = "ERROR_CODE_DECODING_FAILED")).showsPlaying)
        assertFalse(PlaybackState.from(snap(state = Player.STATE_BUFFERING)).copy(loadingStalled = true).showsPlaying)
    }

    @Test fun errorStateIsTheSameForBothScreens() {
        // Both the mini-player and the full-screen player read these two values from the same state.
        val s = PlaybackState.from(snap(error = "ERROR_CODE_IO_FILE_NOT_FOUND"))
        assertFalse(s.showsPlaying)
        assertEquals(PlaybackPhase.ERROR, s.phase)
    }
}
