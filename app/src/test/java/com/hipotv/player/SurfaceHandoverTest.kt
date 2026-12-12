package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceHandoverTest {
    private val a = "a"
    private val b = "b"
    private val c = "c"

    @Test fun validSurfaceBindsNowAndOldLetsGoAfter() {
        val h = SurfaceHandover<String>()
        val plan = h.begin(b, previous = a, surfaceValid = true, hasPlayer = true)
        assertTrue(plan.bindNow)
        assertEquals(listOf(a), plan.release)
        assertFalse(h.isAwaiting(b))
    }

    @Test fun missingSurfaceKeepsOldViewBound() {
        val h = SurfaceHandover<String>()
        val plan = h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        assertFalse(plan.bindNow)
        assertTrue("old view must keep the decoder's surface", plan.release.isEmpty())
        assertTrue(h.isAwaiting(b))
    }

    @Test fun completeBindsAndReleasesOldView() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        val plan = h.complete(b, owner = b)!!
        assertTrue(plan.bindNow)
        assertEquals(listOf(a), plan.release)
        assertFalse(h.isAwaiting(b))
    }

    @Test fun completeForAnotherViewIsIgnored() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        assertNull(h.complete(c, owner = b))
        assertTrue(h.isAwaiting(b))
    }

    @Test fun completeTwiceOnlyActsOnce() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        assertTrue(h.complete(b, owner = b)!!.bindNow)
        assertNull(h.complete(b, owner = b))
    }

    @Test fun completeAfterOwnerChangedOnlyReleases() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        val plan = h.complete(b, owner = null)!!
        assertFalse(plan.bindNow)
        assertEquals(listOf(a), plan.release)
    }

    @Test fun noPlayerBindsImmediately() {
        val h = SurfaceHandover<String>()
        val plan = h.begin(b, previous = a, surfaceValid = false, hasPlayer = false)
        assertTrue(plan.bindNow)
        assertEquals(listOf(a), plan.release)
        assertFalse(h.isAwaiting(b))
    }

    @Test fun firstEverViewHasNothingToRelease() {
        val h = SurfaceHandover<String>()
        val plan = h.begin(a, previous = null, surfaceValid = false, hasPlayer = true)
        assertFalse(plan.bindNow)
        assertTrue(plan.release.isEmpty())
        val done = h.complete(a, owner = a)!!
        assertTrue(done.bindNow)
        assertTrue(done.release.isEmpty())
    }

    @Test fun newerAttachWhileWaitingKeepsTheViewThatStillShows() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true) // a shows, b waits
        val plan = h.begin(c, previous = b, surfaceValid = false, hasPlayer = true)
        assertFalse(plan.bindNow)
        assertEquals("only the unbound waiting view lets go; a still shows the video", listOf(b), plan.release)
        assertTrue(h.isAwaiting(c))
        assertFalse(h.isAwaiting(b))
        val done = h.complete(c, owner = c)!!
        assertEquals(listOf(a), done.release)
    }

    @Test fun newerAttachWithValidSurfaceReleasesBothOthers() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        val plan = h.begin(c, previous = b, surfaceValid = true, hasPlayer = true)
        assertTrue(plan.bindNow)
        assertEquals(setOf(a, b), plan.release.toSet())
        assertNull(h.complete(b, owner = c))
    }

    @Test fun abandonReturnsTheShowingViewOnce() {
        val h = SurfaceHandover<String>()
        h.begin(b, previous = a, surfaceValid = false, hasPlayer = true)
        assertEquals(a, h.abandon())
        assertNull(h.abandon())
        assertFalse(h.isAwaiting(b))
        assertNull(h.complete(b, owner = b))
    }
}
