package com.hipotv.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * The HipoTV audio signature, generated in code so the app needs no sound file and nothing about
 * it can resemble another service. It is a rising "light sweep" that opens into a bright, bell-like
 * chord with a high sparkle on top, about two seconds in all. Free of Android types for testing.
 */
object StartupSynth {
    const val SAMPLE_RATE = 44_100
    const val SECONDS = 1.9

    /** The loudest point is this fraction of full scale at volume 1, so it can never be startling. */
    private const val CEILING = 0.72

    private const val SWEEP_END = 0.9
    private val CHORD_HZ = doubleArrayOf(587.33, 880.0, 1318.51, 1479.98)
    private val CHORD_AT = doubleArrayOf(0.62, 0.66, 0.70, 0.74)

    /** Mono 16-bit samples. [volume] is 0..1; 0 gives silence. Pure, so it can be unit tested. */
    fun synthesize(volume: Float, sampleRate: Int = SAMPLE_RATE): ShortArray {
        val n = (SECONDS * sampleRate).toInt()
        val level = volume.coerceIn(0f, 1f).toDouble()
        val mix = DoubleArray(n)
        val sweepLow = 180.0
        val sweepHigh = 900.0
        val k = ln(sweepHigh / sweepLow)
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate
            var s = 0.0

            // Sweep: frequency climbs exponentially, then falls away just after the chord lands.
            val sweepEnv = when {
                t < SWEEP_END -> (t / SWEEP_END).pow(1.5) * 0.5
                else -> 0.5 * exp(-(t - SWEEP_END) / 0.08)
            }
            if (sweepEnv > 1e-4) {
                val tt = t.coerceAtMost(SWEEP_END)
                val phase = 2 * PI * sweepLow * SWEEP_END / k * (exp(k * tt / SWEEP_END) - 1)
                s += sweepEnv * (sin(phase) + 0.35 * sin(phase * 2) + 0.12 * sin(phase * 1.007))
            }

            // Chord: four FM bells, struck a few hundredths of a second apart so they shimmer.
            for (j in CHORD_HZ.indices) {
                val u = t - CHORD_AT[j]
                if (u < 0) continue
                val env = (1 - exp(-u / 0.004)) * exp(-u / 0.75)
                val bright = 1.6 * exp(-u / 0.25)
                val f = CHORD_HZ[j]
                s += 0.28 / (1 + 0.15 * j) * env * sin(2 * PI * f * t + bright * sin(2 * PI * f * 2.0 * t))
            }

            // A short high sparkle on top.
            val su = t - 0.9
            if (su >= 0) {
                s += 0.1 * (1 - exp(-su / 0.003)) * exp(-su / 0.3) * sin(2 * PI * 2637.02 * t)
            }

            // Soft start and a long, gentle end.
            val fadeIn = (t / 0.015).coerceAtMost(1.0)
            val remaining = SECONDS - t
            val fadeOut = if (remaining < 0.3) 0.5 - 0.5 * cos(PI * (remaining / 0.3)) else 1.0
            mix[i] = s * fadeIn * fadeOut
        }
        var peak = 0.0
        for (x in mix) peak = maxOf(peak, abs(x))
        val scale = if (peak > 0) CEILING * level / peak else 0.0
        return ShortArray(n) { (mix[it] * scale * 32767).toInt().coerceIn(-32768, 32767).toShort() }
    }
}
