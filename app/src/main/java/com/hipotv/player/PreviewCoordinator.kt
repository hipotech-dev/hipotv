package com.hipotv.player

/** Posts work after a delay and hands back a way to cancel it. Android uses a Handler; tests use a fake clock. */
interface PreviewScheduler {
    fun postDelayed(delayMs: Long, block: () -> Unit): () -> Unit
}

/**
 * The thing that actually plays a clip. There is exactly one, reused for every card, and it is never
 * the main playback session's player.
 */
interface PreviewEngine {
    /** Start [videoId]. Callbacks to the coordinator must pass back [token]. */
    fun play(videoId: String, token: Long, withSound: Boolean)

    /** Stop the clip and let go of the decoder. The engine object itself is kept for the next card. */
    fun stopPlayback()

    /** Change sound on the running clip, without touching any other player or the system volume. */
    fun setSound(withSound: Boolean)
}

enum class PreviewPhase { IDLE, PENDING, LOADING, READY, ERROR }

/**
 * Decides which card, if any, is previewing. It has no Android types.
 *
 * Every focus change, stop and error bumps [generation]. Anything asynchronous (the debounce timer, the
 * load timeout, the engine's first-frame and error callbacks) carries the generation it was started
 * with, and is ignored if the generation has moved on. That is what makes fast Up/Down/Left/Right
 * navigation safe: a late callback for card A can never start or mark ready the preview of card C.
 *
 * Only one preview is ever active, and the previous one is stopped before the next one starts.
 */
class PreviewCoordinator(
    private val scheduler: PreviewScheduler,
    private val engine: PreviewEngine,
    private val focusDelayMs: () -> Long,
    private val soundOn: () -> Boolean,
    private val enabled: () -> Boolean,
    private val allowed: () -> Boolean = { true },
    private val loadTimeoutMs: Long = LOAD_TIMEOUT_MS,
) {
    /** The card the remote rests on, whether or not a preview is allowed for it. */
    var focusedId: String? = null
        private set

    /** The card waiting for the focus delay to pass. */
    var pendingId: String? = null
        private set

    /** The card whose clip is loading or playing. */
    var activeId: String? = null
        private set

    var phase: PreviewPhase = PreviewPhase.IDLE
        private set

    var generation: Long = 0
        private set

    /** Called after every change so a UI can redraw. */
    var onChange: () -> Unit = {}

    private val failed = HashSet<String>()
    private var cancelStart: (() -> Unit)? = null
    private var cancelTimeout: (() -> Unit)? = null

    fun onFocus(id: String) {
        cancelTimers()
        generation++
        // The previous preview stops now, before anything about the new card is decided.
        if (activeId != null) engine.stopPlayback()
        activeId = null
        focusedId = id
        if (!enabled()) {
            pendingId = null
            phase = PreviewPhase.IDLE
            log("focus", "$id ignored: previews are off")
            onChange()
            return
        }
        if (id in failed) {
            pendingId = null
            phase = PreviewPhase.ERROR
            log("focus", "$id skipped: failed earlier")
            onChange()
            return
        }
        pendingId = id
        phase = PreviewPhase.PENDING
        val token = generation
        cancelStart = scheduler.postDelayed(focusDelayMs()) { begin(id, token) }
        log("focus", "$id pending gen=$token")
        onChange()
    }

    private fun begin(id: String, token: Long) {
        if (token != generation) return
        cancelStart = null
        if (focusedId != id || !enabled() || !allowed()) {
            pendingId = null
            phase = PreviewPhase.IDLE
            log("begin", "$id refused (focus=$focusedId)")
            onChange()
            return
        }
        pendingId = null
        activeId = id
        phase = PreviewPhase.LOADING
        engine.play(id, token, soundOn())
        cancelTimeout = scheduler.postDelayed(loadTimeoutMs) { onError(token, "timeout") }
        log("begin", "$id loading gen=$token")
        onChange()
    }

    /** The engine drew the first picture of [token]'s clip. */
    fun onFirstFrame(token: Long) {
        if (token != generation || phase != PreviewPhase.LOADING) return
        cancelTimeout?.invoke()
        cancelTimeout = null
        phase = PreviewPhase.READY
        log("firstFrame", "${activeId} gen=$token")
        onChange()
    }

    /** The clip of [token] failed or timed out. The card is not tried again until [clearFailures]. */
    fun onError(token: Long, reason: String) {
        if (token != generation) return
        cancelTimers()
        activeId?.let { failed += it }
        if (activeId != null) engine.stopPlayback()
        log("error", "${activeId} $reason gen=$token")
        activeId = null
        pendingId = null
        phase = PreviewPhase.ERROR
        onChange()
    }

    /** A card lost focus. Ignored when focus has already moved to a newer card. */
    fun onBlur(id: String) {
        if (focusedId != id) return
        stop("blur $id")
    }

    /** The user pressed OK on [id]. The preview ends first so its audio and decoder are gone before the player opens. */
    fun onOpen(id: String) = stop("open $id")

    /** [id] left the list or became unplayable. */
    fun onItemInvalid(id: String) {
        if (focusedId == id || activeId == id || pendingId == id) stop("invalid $id")
    }

    /** Settings changed. Turning previews off stops them; the sound setting reaches a running clip at once. */
    fun onSettingsChanged() {
        if (!enabled()) {
            if (focusedId != null || activeId != null) stop("disabled")
        } else if (activeId != null) {
            engine.setSound(soundOn())
        }
    }

    /** Stops everything. Safe to call at any time and more than once. */
    fun stop(reason: String) {
        generation++
        cancelTimers()
        if (activeId != null) engine.stopPlayback()
        val changed = focusedId != null || pendingId != null || activeId != null || phase != PreviewPhase.IDLE
        focusedId = null
        pendingId = null
        activeId = null
        phase = PreviewPhase.IDLE
        if (changed) {
            log("stop", reason)
            onChange()
        }
    }

    fun clearFailures() = failed.clear()

    private fun cancelTimers() {
        cancelStart?.invoke()
        cancelStart = null
        cancelTimeout?.invoke()
        cancelTimeout = null
    }

    private fun log(what: String, detail: String) = PlaybackLog.ui("preview", what, detail)

    companion object {
        const val LOAD_TIMEOUT_MS = 8_000L
        const val DEFAULT_DELAY_MS = 500L
    }
}
