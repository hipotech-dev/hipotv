package com.hipotv.player

import kotlin.math.ceil

/**
 * Size and line count for the title in the home banner, chosen from the real width of the text column and the
 * length of the title, so a long file name is shown in full instead of being cut with "...".
 *
 * The estimate is deliberately generous (bold type, words that wrap early), so it errs towards a smaller size.
 * Only when even the smallest size would need more than [maxLinesAt] lines does the title get extra lines, and
 * only up to [HARD_MAX_LINES]; a title longer than that is cut, which is a name of several hundred characters.
 */
internal object HeroTitle {
    data class Fit(val sizeSp: Int, val maxLines: Int)

    private val FULL_SIZES = listOf(38, 34, 30, 26, 22, 18)
    private val COMPACT_SIZES = listOf(24, 21, 18, 16, 14)
    private const val CHAR_WIDTH_PER_SP = 0.58f
    private const val FULL_LINES = 4
    private const val COMPACT_LINES = 3
    const val HARD_MAX_LINES = 8

    fun linesNeeded(length: Int, widthDp: Float, sizeSp: Int): Int {
        if (length <= 0) return 1
        val perLine = (widthDp / (sizeSp * CHAR_WIDTH_PER_SP)).toInt().coerceAtLeast(1)
        return ceil(length / perLine.toFloat()).toInt()
    }

    fun fit(length: Int, widthDp: Float, compact: Boolean): Fit {
        val sizes = if (compact) COMPACT_SIZES else FULL_SIZES
        val allowed = if (compact) COMPACT_LINES else FULL_LINES
        for (size in sizes) {
            if (linesNeeded(length, widthDp, size) <= allowed) return Fit(size, allowed)
        }
        val smallest = sizes.last()
        return Fit(smallest, linesNeeded(length, widthDp, smallest).coerceIn(allowed, HARD_MAX_LINES))
    }
}
