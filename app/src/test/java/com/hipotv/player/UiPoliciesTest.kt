package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarPolicyTest {
    @Test fun focusedRailStaysOpen() {
        assertEquals(SidebarAction.OPEN, SidebarPolicy.next(railFocused = true, pinned = false, autoHide = true, dismissedBySelection = false))
    }

    @Test fun leavingTheRailClosesAfterTheDelay() {
        assertEquals(SidebarAction.CLOSE_AFTER_DELAY, SidebarPolicy.next(false, false, true, false))
    }

    /** The reported bug: focus is still on the pressed item, but the menu must close at once. */
    @Test fun choosingADestinationClosesImmediatelyEvenWhileFocused() {
        assertEquals(SidebarAction.CLOSE_NOW, SidebarPolicy.next(railFocused = true, pinned = false, autoHide = true, dismissedBySelection = true))
    }

    @Test fun pinnedSidebarIgnoresSelection() {
        assertEquals(SidebarAction.OPEN, SidebarPolicy.next(true, pinned = true, autoHide = true, dismissedBySelection = true))
    }

    @Test fun autoHideOffKeepsItOpen() {
        assertEquals(SidebarAction.OPEN, SidebarPolicy.next(false, pinned = false, autoHide = false, dismissedBySelection = true))
    }
}

class DoubleBackExitTest {
    @Test fun firstPressOnlyArms() {
        assertFalse(DoubleBackExit().onBack(1_000))
    }

    @Test fun secondPressInsideTheWindowExits() {
        val exit = DoubleBackExit()
        exit.onBack(1_000)
        assertTrue(exit.onBack(2_500))
    }

    @Test fun pressExactlyAtTheWindowEdgeStillExits() {
        val exit = DoubleBackExit(2_000)
        exit.onBack(0)
        assertTrue(exit.onBack(2_000))
    }

    @Test fun latePressStartsTheSequenceAgain() {
        val exit = DoubleBackExit()
        exit.onBack(1_000)
        assertFalse(exit.onBack(4_000))
        assertTrue(exit.onBack(5_000))
    }

    @Test fun exitingDisarms() {
        val exit = DoubleBackExit()
        exit.onBack(0)
        assertTrue(exit.onBack(100))
        assertFalse(exit.onBack(200))
    }

    @Test fun resetDisarms() {
        val exit = DoubleBackExit()
        exit.onBack(0)
        exit.reset()
        assertFalse(exit.onBack(100))
    }
}

class OkHoldGestureTest {
    @Test fun shortPressPassesThroughAsAClick() {
        val g = OkHoldGesture()
        assertEquals(HoldResult.PASS, g.onDown(repeatCount = 0, heldMs = 0))
        assertFalse(g.onUp())
    }

    @Test fun earlyRepeatIsNotAHold() {
        val g = OkHoldGesture(450)
        g.onDown(0, 0)
        assertEquals(HoldResult.PASS, g.onDown(1, 200))
        assertFalse(g.onUp())
    }

    @Test fun holdFiresOnceAndSwallowsTheRelease() {
        val g = OkHoldGesture(450)
        g.onDown(0, 0)
        assertEquals(HoldResult.TRIGGER, g.onDown(1, 500))
        assertEquals(HoldResult.CONSUME, g.onDown(2, 550))
        assertEquals(HoldResult.CONSUME, g.onDown(3, 600))
        assertTrue(g.onUp())
        // The next ordinary press is a normal click again.
        assertEquals(HoldResult.PASS, g.onDown(0, 0))
        assertFalse(g.onUp())
    }
}

class SurfaceOwnerTest {
    @Test fun firstViewBecomesOwner() {
        val s = SurfaceOwner<String>()
        assertNull(s.acquire("mini"))
        assertEquals("mini", s.current)
    }

    @Test fun handoverReturnsThePreviousOwnerToDetach() {
        val s = SurfaceOwner<String>()
        s.acquire("mini")
        assertEquals("mini", s.acquire("full"))
        assertEquals("full", s.current)
    }

    @Test fun acquiringTwiceIsHarmless() {
        val s = SurfaceOwner<String>()
        s.acquire("mini")
        assertNull(s.acquire("mini"))
        assertEquals("mini", s.current)
    }

    /** The black-screen case: the old view's late detach must not clear the new owner. */
    @Test fun lateReleaseFromAnOldOwnerChangesNothing() {
        val s = SurfaceOwner<String>()
        s.acquire("full")
        s.acquire("mini")
        assertFalse(s.release("full"))
        assertEquals("mini", s.current)
    }

    @Test fun ownerCanRelease() {
        val s = SurfaceOwner<Any>()
        val view = Any()
        s.acquire(view)
        assertTrue(s.release(view))
        assertNull(s.current)
    }

    @Test fun rapidHandoversEndWithTheLastView() {
        val s = SurfaceOwner<Int>()
        for (i in 1..50) s.acquire(i)
        assertSame(50, s.current)
        for (i in 1..49) assertFalse(s.release(i))
        assertTrue(s.release(50))
    }
}
