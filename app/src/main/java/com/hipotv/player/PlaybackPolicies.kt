package com.hipotv.player

/**
 * Small decisions about playback that must not depend on Android, so tests can prove them.
 */

/** What opening the full-screen player should do to the shared session. */
internal enum class StartAction {
    /** Show the session as it is. No prepare, seek or media change. */
    ATTACH,
    /** Replace the queue and begin at the requested place. */
    REPLACE,
}

internal object PlayerStartPolicy {
    /**
     * [playingId]/[playingQueue] describe the session right now. [requestedId] is the video the user chose.
     *
     * Choosing the video that is already playing must never rebuild the session: the stored resume
     * position is written every few seconds, so it is older than the live position, and replacing the
     * items would jump back to it (or to zero). The exception is an explicit "from the beginning".
     */
    fun decide(
        playingId: String?,
        playingQueue: List<String>,
        requestedId: String?,
        requestedQueue: List<String>,
        fromBeginning: Boolean,
        /**
         * False when the session is idle, finished, failed or stuck loading. Choosing that video again
         * must start it afresh, otherwise the user is shown the dead session and Play does nothing.
         */
        sessionHealthy: Boolean = true,
    ): StartAction = when {
        requestedId == null -> StartAction.ATTACH
        fromBeginning -> StartAction.REPLACE
        !sessionHealthy -> StartAction.REPLACE
        playingId == requestedId && requestedId in playingQueue -> StartAction.ATTACH
        playingId == requestedId && playingQueue == requestedQueue -> StartAction.ATTACH
        else -> StartAction.REPLACE
    }
}

/**
 * A picture that stops while the sound carries on. The player stays READY and playing, so nothing else notices:
 * the only sign is that no more frames reach the screen. Answers at most [PER_VIDEO] times for one video, so a
 * video that really is one still picture cannot loop.
 */
internal class FrozenPicturePolicy(private val limitMs: Long = LIMIT_MS) {
    private var mediaId: String? = null
    private var attempts = 0
    private var frames = -1
    private var since: Long? = null

    /**
     * Feed this about once a second. [watching] means playing, with a picture already on screen.
     * [renderedFrames] is the decoder's count of frames shown. True when the picture should be restarted now.
     */
    fun frozen(id: String?, watching: Boolean, renderedFrames: Int, nowMs: Long): Boolean {
        if (id.isNullOrEmpty() || !watching) {
            since = null
            return false
        }
        if (mediaId != id) {
            mediaId = id
            attempts = 0
            since = null
        }
        val start = since
        if (start == null || renderedFrames != frames) {
            frames = renderedFrames
            since = nowMs
            return false
        }
        if (nowMs - start < limitMs || attempts >= PER_VIDEO) return false
        attempts++
        since = null
        return true
    }

    companion object {
        const val LIMIT_MS = 3_000L
        const val PER_VIDEO = 3
    }
}

/**
 * One retry for a decoder that failed to start or stopped, for example because another decoder had not been
 * released yet. Once per video, and reaching READY again does not re-arm it, so a bad file cannot loop.
 */
internal class DecoderRetryPolicy {
    private var retried: String? = null

    fun shouldRetry(mediaId: String?): Boolean {
        if (mediaId.isNullOrEmpty() || retried == mediaId) return false
        retried = mediaId
        return true
    }
}

/**
 * Loading must not stay on screen forever. The player says BUFFERING for as long as it waits for data,
 * which on a pulled USB drive is for ever, so the screen needs its own time limit.
 */
internal class LoadingWatchdog(private val limitMs: Long = LIMIT_MS) {
    private var since: Long? = null

    fun reset() {
        since = null
    }

    /** Feed every state change. Returns true once buffering has lasted longer than the limit. */
    fun stalled(buffering: Boolean, nowMs: Long): Boolean {
        if (!buffering) {
            since = null
            return false
        }
        val start = since ?: nowMs.also { since = it }
        return nowMs - start >= limitMs
    }

    companion object {
        const val LIMIT_MS = 15_000L
    }
}

/**
 * Sound without a picture. The player can be READY and playing, with a video track selected and a surface
 * attached, and still never draw a frame: a decoder that started but outputs nothing, or a surface that lost
 * its owner during a hand-over. Nothing reports that as an error, so it looks like audio-only playback.
 * This turns "no first frame for [limitMs] while a picture should be showing" into a state the screens can show.
 */
internal class FirstFrameWatchdog(private val limitMs: Long = LIMIT_MS) {
    private var since: Long? = null
    private var watching: String? = null

    fun reset() {
        since = null
        watching = null
    }

    /**
     * @param shouldShowPicture playing, not buffering, a video track selected, and a view holding the surface.
     * Without a surface nothing can be drawn, so the clock does not run (background playback is not a fault).
     * @param frameRenderedFor the media id whose first frame reached a surface, or null.
     */
    fun missing(mediaId: String?, shouldShowPicture: Boolean, frameRenderedFor: String?, nowMs: Long): Boolean {
        if (mediaId.isNullOrEmpty() || !shouldShowPicture || frameRenderedFor == mediaId) {
            since = null
            return false
        }
        if (watching != mediaId) {
            watching = mediaId
            since = null
        }
        val start = since ?: nowMs.also { since = it }
        return nowMs - start >= limitMs
    }

    companion object {
        /** Five seconds of READY and playing with no frame is not a slow start; the first frame normally takes well under one. */
        const val LIMIT_MS = 5_000L
    }
}

/** Whether the UI is talking to the playback session. A screen that is not connected must say so, not show Loading. */
enum class Connection { DISCONNECTED, CONNECTING, CONNECTED, FAILED }

internal object ReconnectPolicy {
    const val MAX_ATTEMPTS = 5

    /** Waits 0.5 s, 1 s, 2 s, 4 s, 8 s. Null when it is time to give up and show an error. */
    fun delayMs(attempt: Int): Long? = if (attempt in 0 until MAX_ATTEMPTS) 500L shl attempt else null
}

/** What the explicit Exit action must do, in order. Tests check the list; the manager follows it. */
internal enum class ExitStep { STOP_PLAYER, CLEAR_QUEUE, FORGET_SAVED_QUEUE, DETACH_SURFACES, RELEASE_CONTROLLER, STOP_SERVICE, FINISH_TASK }

internal object ExitPolicy {
    val explicitExit: List<ExitStep> = listOf(
        ExitStep.STOP_PLAYER,
        ExitStep.CLEAR_QUEUE,
        ExitStep.FORGET_SAVED_QUEUE,
        ExitStep.DETACH_SURFACES,
        ExitStep.RELEASE_CONTROLLER,
        ExitStep.STOP_SERVICE,
        ExitStep.FINISH_TASK,
    )

    /** Android HOME and Back do none of the playback steps. Leaving by Back on Home follows the "keep playing" setting. */
    fun leavingByBack(keepPlaying: Boolean): List<ExitStep> =
        if (keepPlaying) listOf(ExitStep.FINISH_TASK) else listOf(ExitStep.STOP_PLAYER, ExitStep.STOP_SERVICE, ExitStep.FINISH_TASK)

    val androidHome: List<ExitStep> = emptyList()
}

/**
 * Makes the last request win. Opening the player for video A and then for video B while A is still loading
 * (database read, thumbnail wait, resume question) must never let A finish later and replace B.
 * Every request takes a ticket; only the newest ticket may touch the shared session.
 */
internal class LoadGate {
    @Volatile private var latest = 0L

    /** Starts a request and makes every earlier one stale. */
    fun begin(): Long = synchronized(this) { ++latest }

    fun isCurrent(ticket: Long): Boolean = ticket == latest

    /** Makes every request stale without starting a new one, e.g. when the screen is destroyed. */
    fun invalidate() = synchronized(this) { latest++ }
}

/** Where the picture of the current media stands. Each value needs a different remedy, so none may be merged. */
enum class VideoPipelineState {
    /** Nothing loaded, or the tracks are not known yet (idle, loading). No judgement is possible. */
    UNKNOWN,
    /** A file with no picture at all, playing as intended. Never a failure. */
    AUDIO_ONLY_INTENDED,
    /** A file that should have a picture, but the player found no video track. Source problem. */
    NO_VIDEO_TRACK,
    /** A video track exists and could be decoded, but none is selected. Track selection problem; fixable. */
    TRACK_NOT_SELECTED,
    /** A video track exists, but this device has no decoder for it. Not fixable by retrying. */
    TRACK_UNSUPPORTED,
    /** The decoder failed to start before any frame was drawn. */
    DECODER_INIT_FAILED,
    /** The decoder failed after frames were drawn. */
    DECODER_FAILED_AFTER_START,
    /** Valid playback with no surface to draw on (background, other screen). Normal, not a fault. */
    SURFACE_ABSENT,
    /** A surface is attached and a track is selected, but no frame arrived in time. */
    NO_FRAME_WITH_SURFACE,
    /** A frame was drawn on the current surface, or it is still within the time allowed for the first one. */
    HEALTHY,
}

internal data class VideoPipelineInput(
    val active: Boolean,
    /** Playing and not buffering: tracks are known. */
    val tracksKnown: Boolean,
    /** The library says this file has a picture (codec or size known). True when nothing is known. */
    val fileHasPicture: Boolean,
    val hasVideoTrack: Boolean,
    val videoTrackSupported: Boolean,
    val videoSelected: Boolean,
    val surfaceHeld: Boolean,
    val frameRendered: Boolean,
    /** The no-frame time limit has passed (see [FirstFrameWatchdog]). */
    val frameTimedOut: Boolean,
    val codecErrorBeforeFrame: Boolean,
    val codecErrorAfterFrame: Boolean,
)

internal object VideoPipeline {
    fun classify(i: VideoPipelineInput): VideoPipelineState = when {
        !i.active || !i.tracksKnown -> VideoPipelineState.UNKNOWN
        !i.hasVideoTrack ->
            if (i.fileHasPicture) VideoPipelineState.NO_VIDEO_TRACK else VideoPipelineState.AUDIO_ONLY_INTENDED
        !i.videoSelected ->
            if (i.videoTrackSupported) VideoPipelineState.TRACK_NOT_SELECTED else VideoPipelineState.TRACK_UNSUPPORTED
        i.codecErrorAfterFrame -> VideoPipelineState.DECODER_FAILED_AFTER_START
        i.codecErrorBeforeFrame -> VideoPipelineState.DECODER_INIT_FAILED
        !i.surfaceHeld -> VideoPipelineState.SURFACE_ABSENT
        i.frameRendered -> VideoPipelineState.HEALTHY
        i.frameTimedOut -> VideoPipelineState.NO_FRAME_WITH_SURFACE
        else -> VideoPipelineState.HEALTHY
    }
}

/** One remedy for a missing picture. Ordered from least to most disruptive. */
internal enum class RenderStep {
    /** Give the view's surface to the player again. Fixes a surface the player no longer draws on. */
    REATTACH_SURFACE,
    /** Seek to where it already is. Makes the decoder flush and restart from a key frame; it may have lost its place when the surface went away. */
    RESYNC_DECODER,
    /** Clear any video track override, and switch the video renderer off and on, so it is initialised again. */
    RESET_VIDEO_RENDERER,
    /** Close and reopen the source at the same position. Last resort before giving up. */
    REOPEN_SOURCE,
    /** Nothing worked. The screen must say so; the player keeps playing the sound. */
    GIVE_UP,
}

/**
 * Bounded recovery for a missing picture. It runs a different ladder per [VideoPipelineState], waits [settleMs]
 * after each step for a frame to arrive before trying the next, and never loops: a media id gets at most
 * [LIFETIME_CAP] steps in total, and after GIVE_UP it stays quiet until the media or the cause changes.
 * No Android types, so tests can prove it.
 */
internal class RenderRecoveryPolicy(private val settleMs: Long = SETTLE_MS) {
    private var mediaId: String? = null
    private var attempts = 0
    private var lifetime = 0
    private var lastStepAt = Long.MIN_VALUE / 2
    private var gaveUp = false
    private var ladderFor: VideoPipelineState? = null

    val exhausted: Boolean get() = gaveUp

    /** The step that last ran, so a later healthy frame can be credited to it in the diagnostics. */
    var lastStep: RenderStep? = null
        private set

    /** A new surface or a new load: the ladder may start again, but the lifetime cap stays. */
    fun onSurfaceChanged() {
        attempts = 0
        gaveUp = false
        ladderFor = null
        lastStepAt = Long.MIN_VALUE / 2
    }

    /** A frame was drawn: whatever was wrong is over. Returns the step that fixed it, if one ran. */
    fun onHealthy(): RenderStep? {
        val fixed = lastStep
        attempts = 0
        gaveUp = false
        ladderFor = null
        lastStep = null
        return fixed
    }

    fun reset() {
        mediaId = null
        lifetime = 0
        onSurfaceChanged()
        lastStep = null
    }

    fun next(id: String?, state: VideoPipelineState, nowMs: Long): RenderStep? {
        if (id.isNullOrEmpty()) return null
        if (mediaId != id) {
            mediaId = id
            lifetime = 0
            onSurfaceChanged()
            lastStep = null
        }
        val ladder = ladder(state) ?: return null
        if (ladderFor != state) {
            // A different cause is a different problem: its own ladder, from the first step.
            ladderFor = state
            attempts = 0
            gaveUp = false
        }
        if (gaveUp) return null
        if (nowMs - lastStepAt < settleMs) return null
        if (attempts >= ladder.size || lifetime >= LIFETIME_CAP) {
            gaveUp = true
            lastStep = null
            return RenderStep.GIVE_UP
        }
        val step = ladder[attempts]
        attempts++
        lifetime++
        lastStepAt = nowMs
        lastStep = step
        return step
    }

    private fun ladder(state: VideoPipelineState): List<RenderStep>? = when (state) {
        VideoPipelineState.NO_FRAME_WITH_SURFACE -> listOf(
            RenderStep.REATTACH_SURFACE, RenderStep.RESYNC_DECODER,
            RenderStep.RESET_VIDEO_RENDERER, RenderStep.REOPEN_SOURCE,
        )
        VideoPipelineState.TRACK_NOT_SELECTED -> listOf(RenderStep.RESET_VIDEO_RENDERER)
        VideoPipelineState.DECODER_INIT_FAILED -> listOf(RenderStep.RESET_VIDEO_RENDERER, RenderStep.REOPEN_SOURCE)
        VideoPipelineState.DECODER_FAILED_AFTER_START -> listOf(RenderStep.REATTACH_SURFACE, RenderStep.REOPEN_SOURCE)
        // Nothing to retry: the file or the device cannot show a picture. The screens say so; no step can change that.
        VideoPipelineState.TRACK_UNSUPPORTED, VideoPipelineState.NO_VIDEO_TRACK -> emptyList()
        VideoPipelineState.UNKNOWN, VideoPipelineState.AUDIO_ONLY_INTENDED,
        VideoPipelineState.SURFACE_ABSENT, VideoPipelineState.HEALTHY -> null
    }

    companion object {
        /** Time for a frame to appear after a step. A key frame can be several seconds away on a long-GOP file. */
        const val SETTLE_MS = 4_000L
        const val LIFETIME_CAP = 8
    }
}
