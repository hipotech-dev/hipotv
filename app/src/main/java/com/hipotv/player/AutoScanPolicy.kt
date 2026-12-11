package com.hipotv.player

/**
 * When a change in the system media index should lead to a rescan. A drive being plugged in or a download finishing
 * sends a burst of notifications; they are collapsed into one scan after things go quiet, and automatic scans are
 * spaced out so a busy index cannot keep the drive and the CPU occupied. Free of Android types so it can be unit tested.
 */
object AutoScanPolicy {
    /** No new notification for this long means the burst is over. */
    const val QUIET_MS = 5_000L

    /** Automatic scans start at least this far apart. */
    const val MIN_GAP_MS = 30_000L

    /**
     * False only for notifications that are clearly about pictures or music. An unknown address counts as relevant:
     * a volume being mounted is reported without a media type, and an extra scan is cheaper than a missed one.
     */
    fun relevant(uri: String?): Boolean = uri == null || !(uri.contains("/images/") || uri.contains("/audio/"))

    /** How long to wait before the next automatic scan may start. Zero when none has run yet or the gap has passed. */
    fun waitMs(lastStartMs: Long?, nowMs: Long, minGapMs: Long = MIN_GAP_MS): Long {
        if (lastStartMs == null) return 0
        return (minGapMs - (nowMs - lastStartMs)).coerceIn(0, minGapMs)
    }
}
