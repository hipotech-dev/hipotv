package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StartupSynthTest {
    @Test fun lengthMatchesTheDuration() {
        val samples = StartupSynth.synthesize(1f)
        assertEquals((StartupSynth.SECONDS * StartupSynth.SAMPLE_RATE).toInt(), samples.size)
    }

    @Test fun neverLouderThanTheCeilingAndScalesWithVolume() {
        val full = StartupSynth.synthesize(1f).maxOf { abs(it.toInt()) }
        val half = StartupSynth.synthesize(0.5f).maxOf { abs(it.toInt()) }
        assertTrue("peak $full", full <= 0.73 * 32767)
        assertTrue("peak $full", full > 0.5 * 32767)
        assertTrue(abs(half - full / 2) < 200)
    }

    @Test fun zeroVolumeIsSilent() {
        assertTrue(StartupSynth.synthesize(0f).all { it.toInt() == 0 })
    }

    @Test fun startsAndEndsSoftlySoThereIsNoClick() {
        val s = StartupSynth.synthesize(1f)
        assertTrue(abs(s.first().toInt()) < 200)
        assertTrue(abs(s.last().toInt()) < 200)
    }
}
