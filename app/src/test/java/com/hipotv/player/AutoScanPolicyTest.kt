package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoScanPolicyTest {
    @Test fun videoAndUnknownAddressesAreRelevant() {
        assertTrue(AutoScanPolicy.relevant("content://media/external/video/media/42"))
        assertTrue(AutoScanPolicy.relevant("content://media/external_primary/video/media"))
        assertTrue(AutoScanPolicy.relevant("content://media/1234-abcd/fs_id"))
        assertTrue(AutoScanPolicy.relevant(null))
    }

    @Test fun pictureAndMusicChangesAreIgnored() {
        assertFalse(AutoScanPolicy.relevant("content://media/external/images/media/7"))
        assertFalse(AutoScanPolicy.relevant("content://media/external/audio/media/9"))
    }

    @Test fun theFirstAutomaticScanHasNoWait() {
        assertEquals(0L, AutoScanPolicy.waitMs(null, nowMs = 1_000))
    }

    @Test fun aScanTooSoonAfterTheLastOneWaitsOutTheGap() {
        assertEquals(20_000L, AutoScanPolicy.waitMs(lastStartMs = 0, nowMs = 10_000, minGapMs = 30_000))
        assertEquals(30_000L, AutoScanPolicy.waitMs(lastStartMs = 5_000, nowMs = 5_000, minGapMs = 30_000))
    }

    @Test fun afterTheGapThereIsNoWait() {
        assertEquals(0L, AutoScanPolicy.waitMs(lastStartMs = 0, nowMs = 30_000, minGapMs = 30_000))
        assertEquals(0L, AutoScanPolicy.waitMs(lastStartMs = 0, nowMs = 90_000, minGapMs = 30_000))
    }

    @Test fun aClockThatWentBackwardsNeverWaitsLongerThanTheGap() {
        assertEquals(30_000L, AutoScanPolicy.waitMs(lastStartMs = 50_000, nowMs = 10_000, minGapMs = 30_000))
    }
}
