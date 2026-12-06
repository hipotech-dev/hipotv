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
