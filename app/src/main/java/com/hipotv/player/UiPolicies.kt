package com.hipotv.player

/**
 * Small decision rules for navigation and input, kept free of Android and Compose types so they can
 * be unit tested. The screens only feed them events and act on their answers.
 */

/** What the sidebar should do next. */
internal enum class SidebarAction { OPEN, CLOSE_NOW, CLOSE_AFTER_DELAY }

internal object SidebarPolicy {
    /**
     * [railFocused]: the remote is on the sidebar. [dismissedBySelection]: a destination was just
     * chosen from it. A pinned sidebar, or one with auto-hide off, always stays open; otherwise a
     * chosen destination closes the sidebar at once, even if focus has not left it yet.
     */
    fun next(railFocused: Boolean, pinned: Boolean, autoHide: Boolean, dismissedBySelection: Boolean): SidebarAction =
        when {
            pinned || !autoHide -> SidebarAction.OPEN
            dismissedBySelection -> SidebarAction.CLOSE_NOW
            railFocused -> SidebarAction.OPEN
            else -> SidebarAction.CLOSE_AFTER_DELAY
        }
}

/**
 * "Press Back again to exit". The first press only arms it; a second press inside [windowMs] exits;
 * a press after the window starts over. Time is passed in so tests do not need a clock.
 */
internal class DoubleBackExit(private val windowMs: Long = 2000L) {
    private var armedAt: Long? = null

    /** Returns true when the app should exit now; false means show the hint. */
    fun onBack(nowMs: Long): Boolean {
        val first = armedAt
        if (first != null && nowMs - first in 0..windowMs) {
            armedAt = null
            return true
        }
        armedAt = nowMs
        return false
    }

    fun reset() {
        armedAt = null
    }
}

/**
 * Tells a short press of OK from a held one. The remote repeats the key while it is held, so a
 * repeat that arrives at least [holdMs] after the first press means "hold". A hold performs the
 * secondary action once and swallows the release, so it does not also count as a click.
 */
internal class OkHoldGesture(private val holdMs: Long = 450L) {
    private var fired = false

    /** True when the event was a completed hold that the caller should treat as the secondary action. */
    fun onDown(repeatCount: Int, heldMs: Long): HoldResult {
        if (repeatCount <= 0) {
            fired = false
            return HoldResult.PASS
        }
        if (fired) return HoldResult.CONSUME
        return if (heldMs >= holdMs) {
            fired = true
            HoldResult.TRIGGER
        } else {
            HoldResult.PASS
        }
    }

    /** True when the release belongs to a hold and must not reach the click handler. */
    fun onUp(): Boolean {
        val was = fired
        fired = false
        return was
    }
}

internal enum class HoldResult { PASS, TRIGGER, CONSUME }

/**
 * Which view owns the one video surface. Handing it to a new view returns the previous owner so the
 * caller can detach it; releasing from a view that no longer owns the surface does nothing, so a
 * late detach can never blank the picture of the view that took over.
 */
internal class SurfaceOwner<T : Any> {
    var current: T? = null
        private set

    /** Makes [view] the owner. Returns the view that has to let go, or null. */
    fun acquire(view: T): T? {
        val previous = current
        current = view
        return previous.takeIf { it !== view }
    }

    /** Returns true only when [view] really was the owner and no longer is. */
    fun release(view: T): Boolean {
        if (current !== view) return false
        current = null
        return true
    }
}

/**
 * One quiet re-bind of the picture surface per video, when it is playing with a picture expected and no frame has
 * reached the view yet. It is the fast answer (about a second) to a surface that was handed over or created without
 * the player drawing on it; the slower [RenderRecoveryPolicy] ladder stays behind it for everything else.
 */
internal class PictureKickPolicy {
    private var kickedFor: String? = null

    fun reset() {
        kickedFor = null
    }

    /** True once per [mediaId]; false when a frame was drawn, no picture is expected, or it already ran. */
    fun shouldKick(mediaId: String?, pictureExpected: Boolean, frameRenderedFor: String?): Boolean {
        if (mediaId.isNullOrEmpty() || !pictureExpected || frameRenderedFor == mediaId) return false
        if (kickedFor == mediaId) return false
        kickedFor = mediaId
        return true
    }
}
