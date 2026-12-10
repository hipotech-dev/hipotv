package com.hipotv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeBreakerTest {
    private var now = 0L
    private fun breaker() = ProbeBreaker(threshold = 3, cooldownMs = 1_000, clock = { now })

    @Test fun staysOpenForWorkBelowTheThreshold() {
        val b = breaker()
        repeat(2) { b.timedOut("usb") }
        assertTrue(b.allow("usb"))
    }

    @Test fun refusesWorkAfterRepeatedTimeoutsUntilTheCooldownEnds() {
        val b = breaker()
        repeat(3) { b.timedOut("usb") }
        assertFalse(b.allow("usb"))
        now = 999
        assertFalse(b.allow("usb"))
        now = 1_000
        assertTrue(b.allow("usb"))
    }

    @Test fun oneMoreTimeoutAfterTheCooldownClosesItAgain() {
        val b = breaker()
        repeat(3) { b.timedOut("usb") }
        now = 1_000
        assertTrue(b.allow("usb"))
        b.timedOut("usb")
        assertFalse(b.allow("usb"))
    }

    @Test fun aSuccessForgetsEarlierTimeouts() {
        val b = breaker()
        repeat(2) { b.timedOut("usb") }
        b.succeeded("usb")
        b.timedOut("usb")
        assertTrue(b.allow("usb"))
    }

    @Test fun volumesAreIndependent() {
        val b = breaker()
        repeat(3) { b.timedOut("usb") }
        assertFalse(b.allow("usb"))
        assertTrue(b.allow("primary"))
    }
}
