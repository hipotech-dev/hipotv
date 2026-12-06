package com.hipotv.player

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StallRecoveryPolicyTest {
    private val limit = 7_000L
    private val policy = StallRecoveryPolicy(limit)

    @Test fun nothingHappensBeforeTheLimit() {
        assertNull(policy.check("a", true, 5, 0))
        assertNull(policy.check("a", true, 5, 3_000))
        assertNull(policy.check("a", true, 5, 6_999))
    }

    @Test fun theFirstStepSwitchesHowTheFileIsRead() {
        policy.check("a", true, 5, 0)
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.check("a", true, 5, 7_000))
    }

    @Test fun progressRestartsTheClock() {
        policy.check("a", true, 5, 0)
        assertNull(policy.check("a", true, 6, 6_000)) // buffered a little more: slow, not stuck
        assertNull(policy.check("a", true, 6, 12_000))
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.check("a", true, 6, 13_000))
    }

    @Test fun theLadderRunsInOrderAndGivesUpOnce() {
        val steps = ArrayList<RecoveryStep>()
        var now = 0L
        repeat(60) {
            policy.check("a", true, 5, now)?.let { steps += it }
            now += 1_000
        }
        assertEquals(
            listOf(
                RecoveryStep.SWITCH_SOURCE,
                RecoveryStep.RESTART_FROM_START,
                RecoveryStep.SWITCH_AND_RESTART,
                RecoveryStep.GIVE_UP,
            ),
            steps,
        )
        assertTrue(policy.exhausted)
    }

    @Test fun notBufferingStopsTheClock() {
        policy.check("a", true, 5, 0)
        assertNull(policy.check("a", false, 5, 6_000))
        assertNull(policy.check("a", true, 5, 6_500)) // a new window starts here
        assertNull(policy.check("a", true, 5, 12_000))
    }

    @Test fun beingReadyForgetsEarlierAttempts() {
        policy.check("a", true, 5, 0)
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.check("a", true, 5, 7_000))
        policy.onHealthy()
        policy.check("a", true, 9, 20_000)
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.check("a", true, 9, 27_000))
    }

    @Test fun anotherVideoStartsFromTheTopOfTheLadder() {
        policy.check("a", true, 5, 0)
        policy.check("a", true, 5, 7_000)
        policy.check("b", true, 1, 8_000)
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.check("b", true, 1, 15_000))
    }

    @Test fun readErrorsUseTheLadderButNeverGiveUp() {
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.onError("a"))
        assertEquals(RecoveryStep.RESTART_FROM_START, policy.onError("a"))
        assertEquals(RecoveryStep.SWITCH_AND_RESTART, policy.onError("a"))
        assertNull(policy.onError("a"))
        assertNull(policy.onError("a"))
    }

    @Test fun resetStartsOver() {
        policy.onError("a"); policy.onError("a"); policy.onError("a"); policy.onError("a")
        policy.reset()
        assertEquals(RecoveryStep.SWITCH_SOURCE, policy.onError("a"))
    }

    @Test fun noMediaMeansNothingToRecover() {
        assertNull(policy.check(null, true, 5, 100_000))
        assertNull(policy.onError(null))
    }
}

class PlaybackPriorityTest {
    @After fun tearDown() = PlaybackPriority.reset()

    @Test fun quietByDefaultSoWaitingReturnsAtOnce() = runBlocking {
        PlaybackPriority.reset()
        PlaybackPriority.awaitQuiet() // must not hang
        assertFalse(PlaybackPriority.loading.value)
    }

    @Test fun loadingBlocksAndALingerKeepsItBlockedBriefly() {
        PlaybackPriority.report(true, 1_000)
        assertTrue(PlaybackPriority.loading.value)
        PlaybackPriority.report(false, 2_000) // loading just ended: still lingering
        assertTrue(PlaybackPriority.loading.value)
        PlaybackPriority.report(false, 4_100)
        assertFalse(PlaybackPriority.loading.value)
    }
}
