package com.hipotv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureKickPolicyTest {
    @Test fun kicksOncePerVideoWhenNoFrame() {
        val p = PictureKickPolicy()
        assertTrue(p.shouldKick("a", true, null))
        assertFalse(p.shouldKick("a", true, null))
        assertTrue(p.shouldKick("b", true, "a"))
    }

    @Test fun neverKicksWhenFrameDrawnOrNoPictureExpected() {
        val p = PictureKickPolicy()
        assertFalse(p.shouldKick("a", true, "a"))
        assertFalse(p.shouldKick("a", false, null))
        assertFalse(p.shouldKick(null, true, null))
        assertTrue(p.shouldKick("a", true, null))
    }

    @Test fun resetAllowsAnotherKick() {
        val p = PictureKickPolicy()
        assertTrue(p.shouldKick("a", true, null))
        p.reset()
        assertTrue(p.shouldKick("a", true, null))
    }
}
