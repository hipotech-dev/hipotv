package com.hipotv.player

import java.util.ArrayDeque

/**
 * Structured playback diagnostics. Every line carries the same [sessionId], so navigation, surface and
 * player events from one app run can be lined up with `adb logcat -s HipoPlayback`.
 *
 * It has no Android types: [sink] defaults to logcat but tests replace it. The last [CAPACITY] lines are
 * kept in memory so [UnexpectedPauseDetector] can look back at what led to a pause.
 */
object PlaybackLog {
    const val TAG = "HipoPlayback"
    private const val CAPACITY = 300

    /** One id per process start. Printed on every line. */
    val sessionId: String = java.lang.Long.toString(System.nanoTime() and 0xFFFFFF, 36)

    data class Entry(val atMs: Long, val kind: Kind, val source: String, val what: String, val detail: String)

    enum class Kind {
        /** A command the app sent to the player (pause, stop, prepare, seek, setMediaItems, release). */
        COMMAND,
        /** Something the player reported (play-when-ready changed, first frame, decoder error). */
        PLAYER,
        /** A screen, surface or lifecycle event. */
        UI,
    }

    @Volatile var sink: (String) -> Unit = { line -> androidLog(line) }
    @Volatile var clock: () -> Long = { System.currentTimeMillis() }

    private val entries = ArrayDeque<Entry>()

    fun command(source: String, what: String, detail: String = "") = add(Kind.COMMAND, source, what, detail)
    fun player(what: String, detail: String = "") = add(Kind.PLAYER, "player", what, detail)
    fun ui(source: String, what: String, detail: String = "") = add(Kind.UI, source, what, detail)

    @Synchronized
    private fun add(kind: Kind, source: String, what: String, detail: String) {
        val entry = Entry(clock(), kind, source, what, detail)
        entries.addLast(entry)
        while (entries.size > CAPACITY) entries.removeFirst()
        sink("[$sessionId] ${kind.name.lowercase()} $source $what${if (detail.isEmpty()) "" else " $detail"}")
    }

    @Synchronized
    fun recent(): List<Entry> = entries.toList()

    @Synchronized
    fun clear() = entries.clear()

    private fun androidLog(line: String) {
        try {
            // Release builds never print where a file is or what it is called (see LogRedactor).
            android.util.Log.i(TAG, if (AppLog.debug) line else LogRedactor.redact(line))
        } catch (_: Throwable) {
            // Plain JVM unit tests have no logcat.
        }
    }
}

/**
 * Finds pauses nobody asked for. A pause the player reports because of a user request or a remote
 * command is only legitimate when the app sent a pause command shortly before. A pause caused by lost
 * audio focus or an unplugged output is reported with its own reason and is never "unexpected".
 */
object UnexpectedPauseDetector {
    const val WINDOW_MS = 1500L

    /** Reasons Media3 gives for [androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_*] that did not come from this app. */
    const val REASON_USER_REQUEST = "USER_REQUEST"
    const val REASON_REMOTE = "REMOTE"

    /** True when the entry at [index] is a pause reported by the player with no matching command before it. */
    fun isUnexpected(log: List<PlaybackLog.Entry>, index: Int): Boolean {
        val e = log[index]
        if (e.kind != PlaybackLog.Kind.PLAYER || e.what != "playWhenReady=false") return false
        // Only reasons that mean "someone told the player to pause" can be unexpected; the rest explain themselves.
        if (e.detail != REASON_USER_REQUEST && e.detail != REASON_REMOTE) return false
        return log.subList(0, index).none {
            it.kind == PlaybackLog.Kind.COMMAND && (it.what == "pause" || it.what == "stop") &&
                e.atMs - it.atMs in 0..WINDOW_MS
        }
    }

    fun findAll(log: List<PlaybackLog.Entry>): List<PlaybackLog.Entry> =
        log.indices.filter { isUnexpected(log, it) }.map { log[it] }
}
