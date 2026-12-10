package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchedThresholdTest {
    private val hour = 3_600_000L

    @Test fun defaultStaysAtNinetyPercent() {
        assertTrue(Rules.isWatched((hour * 0.9).toLong(), hour))
        assertFalse(Rules.isWatched((hour * 0.89).toLong(), hour))
    }

    @Test fun aLowerThresholdMarksWatchedEarlier() {
        val at85 = (hour * 0.85).toLong()
        assertFalse(Rules.isWatched(at85, hour))
        assertTrue(Rules.isWatched(at85, hour, fraction = 0.8))
    }

    @Test fun aHigherThresholdKeepsTheResumePoint() {
        val at92 = (hour * 0.92).toLong()
        assertEquals(0L, Rules.resumePosition(at92, hour))
        assertEquals(at92, Rules.resumePosition(at92, hour, fraction = 0.95))
    }

    @Test fun progressUpdateFollowsTheThreshold() {
        val at85 = (hour * 0.85).toLong()
        assertFalse(Rules.progressUpdate(at85, hour)!!.watched)
        val update = Rules.progressUpdate(at85, hour, fraction = 0.8)!!
        assertTrue(update.watched)
        assertEquals(0L, update.position)
    }

    @Test fun anEarlySkipStillDoesNotEraseProgress() {
        assertNull(Rules.progressUpdate(1_000, hour, fraction = 0.8))
    }
}
