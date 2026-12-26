package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlayerStartPolicyTest {
    private val queue = listOf("a", "b", "c")

    @Test fun expandingTheMiniPlayerOnlyAttaches() {
        assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("b", queue, null, emptyList(), false))
    }

    @Test fun chosingThePlayingVideoFromAnotherListDoesNotRebuildTheSession() {
        // The grid the user opened it from is not the queue that is playing. Replacing would seek back to the stored position.
        assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("b", queue, "b", listOf("x", "b", "y"), false))
    }

    @Test fun chosingThePlayingVideoFromTheSameQueueAttaches() {
        assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("b", queue, "b", queue, false))
    }

    @Test fun anExplicitStartFromTheBeginningStillReplaces() {
        assertEquals(StartAction.REPLACE, PlayerStartPolicy.decide("b", queue, "b", queue, true))
    }

    @Test fun aDifferentVideoReplacesTheQueue() {
        assertEquals(StartAction.REPLACE, PlayerStartPolicy.decide("b", queue, "z", listOf("z"), false))
        assertEquals(StartAction.REPLACE, PlayerStartPolicy.decide(null, emptyList(), "z", listOf("z"), false))
    }

    /** Navigation (Home, Search, Favorites, Playlists, Settings...) never produces a start request at all, so the session is untouched. */
    @Test fun repeatedNavigationRequestsNeverReplaceThePlayingVideo() {
        repeat(100) {
            assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("b", queue, null, emptyList(), false))
            assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("b", queue, "b", queue.shuffled(), false))
        }
    }
}

class LoadingWatchdogTest {
    @Test fun loadingIsFineForAWhileThenStalls() {
        val w = LoadingWatchdog(limitMs = 15_000)
        assertFalse(w.stalled(true, 0))
        assertFalse(w.stalled(true, 14_999))
        assertTrue(w.stalled(true, 15_000))
    }

    @Test fun playbackStartingClearsTheTimer() {
        val w = LoadingWatchdog(limitMs = 15_000)
        w.stalled(true, 0)
        assertFalse(w.stalled(false, 10_000))
        assertFalse("a new loading period starts from zero", w.stalled(true, 20_000))
        assertTrue(w.stalled(true, 35_000))
    }

    @Test fun neverStalledWhenNotBuffering() {
        val w = LoadingWatchdog(limitMs = 1)
        assertFalse(w.stalled(false, 0))
        assertFalse(w.stalled(false, 1_000_000))
    }
}

class ReconnectPolicyTest {
    @Test fun backsOffThenGivesUp() {
        assertEquals(500L, ReconnectPolicy.delayMs(0))
        assertEquals(1000L, ReconnectPolicy.delayMs(1))
        assertEquals(8000L, ReconnectPolicy.delayMs(4))
        assertNull(ReconnectPolicy.delayMs(ReconnectPolicy.MAX_ATTEMPTS))
        assertNull(ReconnectPolicy.delayMs(-1))
    }
}

class ExitPolicyTest {
    @Test fun explicitExitStopsEverythingInOrder() {
        val steps = ExitPolicy.explicitExit
        assertEquals(ExitStep.STOP_PLAYER, steps.first())
        assertEquals(ExitStep.FINISH_TASK, steps.last())
        assertTrue(steps.indexOf(ExitStep.CLEAR_QUEUE) < steps.indexOf(ExitStep.STOP_SERVICE))
        assertTrue("the saved queue must be forgotten or a media button could revive playback",
            ExitStep.FORGET_SAVED_QUEUE in steps)
        assertTrue(steps.indexOf(ExitStep.RELEASE_CONTROLLER) < steps.indexOf(ExitStep.STOP_SERVICE))
    }

    @Test fun androidHomeDoesNothingToPlayback() {
        assertTrue(ExitPolicy.androidHome.isEmpty())
    }

    @Test fun backOnHomeKeepsPlayingWhenTheUserChoseThat() {
        assertEquals(listOf(ExitStep.FINISH_TASK), ExitPolicy.leavingByBack(keepPlaying = true))
        assertTrue(ExitStep.STOP_SERVICE in ExitPolicy.leavingByBack(keepPlaying = false))
    }
}

class UnexpectedPauseDetectorTest {
    private var t = 0L

    @Before fun setUp() {
        PlaybackLog.sink = {}
        PlaybackLog.clock = { t }
        PlaybackLog.clear()
        t = 0
    }

    @Test fun aPauseTheAppAskedForIsExpected() {
        PlaybackLog.command("MiniPlayer", "pause")
        t = 40
        PlaybackLog.player("playWhenReady=false", "USER_REQUEST")
        assertTrue(UnexpectedPauseDetector.findAll(PlaybackLog.recent()).isEmpty())
    }

    @Test fun aPauseWithNoCommandIsFlagged() {
        t = 5000
        PlaybackLog.player("playWhenReady=false", "USER_REQUEST")
        assertEquals(1, UnexpectedPauseDetector.findAll(PlaybackLog.recent()).size)
    }

    @Test fun aRemotePauseWithNoCommandIsFlagged() {
        PlaybackLog.command("PlayerActivity", "seekTo")
        t = 100
        PlaybackLog.player("playWhenReady=false", "REMOTE")
        assertEquals(1, UnexpectedPauseDetector.findAll(PlaybackLog.recent()).size)
    }

    @Test fun lostAudioFocusExplainsItselfAndIsNotFlagged() {
        t = 9000
        PlaybackLog.player("playWhenReady=false", "AUDIO_FOCUS_LOSS")
        PlaybackLog.player("playWhenReady=false", "AUDIO_BECOMING_NOISY")
        assertTrue(UnexpectedPauseDetector.findAll(PlaybackLog.recent()).isEmpty())
    }

    @Test fun anOldPauseCommandDoesNotExcuseALaterPause() {
        PlaybackLog.command("MiniPlayer", "pause")
        t = UnexpectedPauseDetector.WINDOW_MS + 1
        PlaybackLog.player("playWhenReady=false", "USER_REQUEST")
        assertEquals(1, UnexpectedPauseDetector.findAll(PlaybackLog.recent()).size)
    }

    @Test fun anAppStopExplainsThePause() {
        PlaybackLog.command("exit", "stop")
        t = 10
        PlaybackLog.player("playWhenReady=false", "USER_REQUEST")
        assertTrue(UnexpectedPauseDetector.findAll(PlaybackLog.recent()).isEmpty())
    }
}

class SurfaceOwnershipRegressionTest {
    @Test fun aStaleScreenNeverDetachesANewerOwner() {
        val owner = SurfaceOwner<String>()
        owner.acquire("full")
        assertEquals("full", owner.acquire("mini"))
        assertFalse("full screen's late detach must be ignored", owner.release("full"))
        assertEquals("mini", owner.current)
    }

    @Test fun rapidHandoverBetweenScreensEndsWithTheLastOwner() {
        val owner = SurfaceOwner<String>()
        val views = listOf("mini", "full", "mini2", "full2")
        repeat(200) { i -> owner.acquire(views[i % views.size]) }
        val last = views[199 % views.size]
        views.filter { it != last }.forEach { assertFalse(owner.release(it)) }
        assertEquals(last, owner.current)
        assertTrue(owner.release(last))
        assertNull(owner.current)
    }

    @Test fun reattachingTheSameViewIsNotAHandover() {
        val owner = SurfaceOwner<String>()
        owner.acquire("mini")
        assertNull(owner.acquire("mini"))
        assertEquals("mini", owner.current)
    }

    @Test fun detachThenReattachRestoresTheOutput() {
        val owner = SurfaceOwner<String>()
        owner.acquire("mini")
        assertTrue(owner.release("mini"))
        assertNull(owner.current)
        assertNull(owner.acquire("mini"))
        assertEquals("mini", owner.current)
    }
}

class UnhealthySessionStartTest {
    private val queue = listOf("a", "b")

    @Test fun choosingTheStuckVideoAgainRestartsItInsteadOfShowingTheDeadSession() {
        assertEquals(StartAction.REPLACE, PlayerStartPolicy.decide("a", queue, "a", queue, false, sessionHealthy = false))
    }

    @Test fun aHealthySessionIsStillJustAttached() {
        assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("a", queue, "a", queue, false, sessionHealthy = true))
    }

    @Test fun expandingTheMiniPlayerAlwaysAttaches() {
        assertEquals(StartAction.ATTACH, PlayerStartPolicy.decide("a", queue, null, emptyList(), false, sessionHealthy = false))
    }

    @Test fun resettingTheWatchdogStartsLoadingFromZero() {
        val w = LoadingWatchdog(limitMs = 1000)
        w.stalled(true, 0)
        assertTrue(w.stalled(true, 1000))
        w.reset()
        assertFalse(w.stalled(true, 1500))
        assertTrue(w.stalled(true, 2500))
    }
}

class DecoderRetryPolicyTest {
    @org.junit.Test fun retriesOncePerVideo() {
        val p = DecoderRetryPolicy()
        org.junit.Assert.assertTrue(p.shouldRetry("a"))
        org.junit.Assert.assertFalse(p.shouldRetry("a"))
        org.junit.Assert.assertTrue(p.shouldRetry("b"))
        org.junit.Assert.assertFalse(p.shouldRetry(null))
    }
}

class FrozenPicturePolicyTest {
    @org.junit.Test fun answersOnlyWhenFramesStopWhileWatching() {
        val p = FrozenPicturePolicy(limitMs = 1000)
        org.junit.Assert.assertFalse(p.frozen("a", true, 10, 0))
        org.junit.Assert.assertFalse(p.frozen("a", true, 40, 900))
        org.junit.Assert.assertFalse(p.frozen("a", true, 40, 1800))
        org.junit.Assert.assertTrue(p.frozen("a", true, 40, 1900))
    }

    @org.junit.Test fun pauseStartsTheClockAgain() {
        val p = FrozenPicturePolicy(limitMs = 1000)
        p.frozen("a", true, 10, 0)
        org.junit.Assert.assertFalse(p.frozen("a", false, 10, 500))
        org.junit.Assert.assertFalse(p.frozen("a", true, 10, 5000))
    }

    @org.junit.Test fun stopsAfterTheLimitForOneVideo() {
        val p = FrozenPicturePolicy(limitMs = 1000)
        var answers = 0
        for (s in 0L..60L) if (p.frozen("a", true, 10, s * 1000)) answers++
        org.junit.Assert.assertTrue(answers == FrozenPicturePolicy.PER_VIDEO)
    }
}
