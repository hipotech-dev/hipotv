package com.hipotv.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** What the playback service does, in order, when a video stays in "loading" without making progress. */
internal enum class RecoveryStep {
    /** Read the file the other way (direct file path <-> content resolver) and reopen at the same position. */
    SWITCH_SOURCE,

    /** Same way as now, but from the start: the resume position may be what the file cannot seek to. */
    RESTART_FROM_START,

    /** The other way, from the start. Together with the two steps above, both ways are tried at both positions. */
    SWITCH_AND_RESTART,

    /** Nothing worked. The screens show "Still loading" with a retry. The player keeps trying quietly. */
    GIVE_UP,
}

/**
 * Turns "buffering with no progress" into a ladder of real recovery attempts, so a stuck load fixes itself
 * instead of waiting for the user to press Play. No Android types, so tests can prove it.
 *
 * Progress is any change in [progressMarker] (position + buffered position): a slow drive that is still
 * delivering data is never treated as stuck.
 */
internal class StallRecoveryPolicy(private val stallMs: Long = STALL_MS) {
    private var mediaId: String? = null
    private var attempts = 0
    private var since: Long? = null
    private var lastMarker = Long.MIN_VALUE
    private var gaveUp = false

    fun reset() {
        mediaId = null
        attempts = 0
        since = null
        lastMarker = Long.MIN_VALUE
        gaveUp = false
    }

    /** The player is READY: whatever was wrong is over. */
    fun onHealthy() {
        attempts = 0
        since = null
        gaveUp = false
    }

    /**
     * Feed this about once a second. Returns the step to run now, or null.
     * [buffering] must already include "the user wants it playing".
     */
    fun check(id: String?, buffering: Boolean, progressMarker: Long, nowMs: Long): RecoveryStep? {
        if (id.isNullOrEmpty() || !buffering) {
            since = null
            return null
        }
        if (mediaId != id) {
            mediaId = id
            attempts = 0
            gaveUp = false
            since = null
            lastMarker = Long.MIN_VALUE
        }
        if (progressMarker != lastMarker) {
            lastMarker = progressMarker
            since = nowMs
            return null
        }
        val start = since ?: nowMs.also { since = it }
        if (nowMs - start < stallMs) return null
        since = nowMs // the next attempt gets a fresh window
        return nextStep()
    }

    /** A source read error (not a stall). Same ladder, but never GIVE_UP: the error is already on screen. */
    fun onError(id: String?): RecoveryStep? {
        if (id.isNullOrEmpty()) return null
        if (mediaId != id) {
            mediaId = id
            attempts = 0
            gaveUp = false
            since = null
            lastMarker = Long.MIN_VALUE
        }
        return nextStep()?.takeIf { it != RecoveryStep.GIVE_UP }
    }

    private fun nextStep(): RecoveryStep? {
        if (attempts < 3) attempts++
        else {
            // Every step has run. GIVE_UP is reported once; after that the policy stays quiet.
            if (gaveUp) return null
            gaveUp = true
            return RecoveryStep.GIVE_UP
        }
        return when (attempts) {
            1 -> RecoveryStep.SWITCH_SOURCE
            2 -> RecoveryStep.RESTART_FROM_START
            else -> RecoveryStep.SWITCH_AND_RESTART
        }
    }

    /** True once every step has been tried. */
    val exhausted: Boolean get() = gaveUp

    companion object {
        /** Seven seconds without a single byte of progress. A healthy local file is ready in well under one. */
        const val STALL_MS = 7_000L
    }
}

/**
 * Background media work (thumbnail frames, scan probes) must not compete with a video that is starting.
 * A TV box has a few hardware decoders and one slow USB bus; a thumbnail decode or a scan probe in that
 * moment is how a load never finishes. While a video is loading, and for [LINGER_MS] after, that work waits.
 */
object PlaybackPriority {
    private const val LINGER_MS = 3_000L
    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    @Volatile private var lastLoadingAt = Long.MIN_VALUE / 2

    /** A picture is being decoded for playback right now. Thumbnail work then goes one frame at a time. */
    @Volatile var videoPlaying = false

    /** Called by the playback service on every state change and once a second. */
    fun report(loadingNow: Boolean, nowMs: Long) {
        if (loadingNow) lastLoadingAt = nowMs
        _loading.value = loadingNow || nowMs - lastLoadingAt < LINGER_MS
    }

    fun reset() {
        lastLoadingAt = Long.MIN_VALUE / 2
        videoPlaying = false
        _loading.value = false
    }

    /** Returns at once when nothing is loading; otherwise suspends (no thread is held) until it is quiet. */
    suspend fun awaitQuiet() {
        if (!_loading.value) return
        _loading.first { !it }
    }
}
