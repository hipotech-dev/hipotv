@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import java.util.WeakHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The user's choice for what happens when they leave the full-screen player. */
object PlaybackSettings {
    private const val KEY = "continue_in_background"

    /** Default on: leaving the player keeps playing in the mini-player, PiP or background. */
    fun continueInBackground(context: Context) =
        context.getSharedPreferences("player", Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setContinueInBackground(context: Context, value: Boolean) {
        context.getSharedPreferences("player", Context.MODE_PRIVATE).edit().putBoolean(KEY, value).apply()
    }
}

/**
 * The app's single connection to [HipoPlaybackService]. The player screen and the mini-player both
 * use it, so they control one session and share one [state]. Call from the main thread.
 *
 * Screens only ever attach to and detach from this. They never own the player: leaving a screen removes
 * its surface and its callbacks and nothing else. If the connection drops, the last known playback
 * information stays on screen marked as disconnected while the manager reconnects to the same session.
 */
class PlaybackManager(private val app: Application) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private val _connection = MutableStateFlow(Connection.DISCONNECTED)
    val connection: StateFlow<Connection> = _connection.asStateFlow()

    var controller: MediaController? = null
        private set
    private var future: ListenableFuture<MediaController>? = null

    private class Waiter(val block: (MediaController) -> Unit, val onFailure: () -> Unit)
    private val waiting = ArrayList<Waiter>()

    private val handler = Handler(Looper.getMainLooper())
    private var reconnectAttempt = 0
    private var reconnect: Runnable? = null

    /** False after an explicit stop or exit: nothing may reconnect or start the service again by itself. */
    private var wantConnected = false
    /**
     * The service now recovers stuck loads by itself (see StallRecoveryPolicy) and reports when every step failed.
     * This timer is only the backstop for a service that cannot report, so it waits longer than the whole ladder.
     */
    private val watchdog = LoadingWatchdog(limitMs = 40_000L)
    private val frameWatchdog = FirstFrameWatchdog()

    /** Bounded, classified answers to a picture that does not appear. See [RenderRecoveryPolicy]. */
    private val renderRecovery = RenderRecoveryPolicy()
    private val pictureKick = PictureKickPolicy()

    /** When the video renderer was switched off by [RenderStep.RESET_VIDEO_RENDERER]; it is always switched back on. */
    private var videoOffSince: Long? = null

    /** The one view that currently shows the video. Setting a new owner takes the surface from the old one. */
    private val surface = SurfaceOwner<PlayerView>()
    private val handover = SurfaceHandover<PlayerView>()
    /** The view whose surface was just bound by [completeHandover]; the full-screen callback must not rebind it again. */
    private var freshlyBound: PlayerView? = null
    /** A view that asked for a new decoder once the running video is bound to it. See [attach]. */
    private var freshDecoderFor: PlayerView? = null
    /** When the running video was last given a surface. A first frame needs a moment after this. */
    private var surfaceGivenAt = 0L

    /**
     * A TCL TV's Realtek decoder froze 4K AV1 after a running decoder was given another surface. On such a device
     * the decoder is created on the screen it draws on, and is never carried to another one.
     */
    private val realtek by lazy {
        runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                .any { !it.isEncoder && it.name.contains("realtek", ignoreCase = true) }
        }.getOrDefault(false)
    }
    private val loggedSurfaces = WeakHashMap<SurfaceView, Boolean>()

    init {
        // The service is about to release its player: the view must stop drawing on it first.
        HipoPlaybackService.onRendererReleasing = {
            surface.current?.player = null
            handover.abandon()?.player = null
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }

    /**
     * What the view should draw from: the session's own player when it is in this process (the surface is then
     * handed over synchronously, see [HipoPlaybackService.rendererPlayer]), otherwise the controller. Either way
     * there is exactly one ExoPlayer; this only decides which handle the view talks to.
     */
    private fun desiredPlayer(): Player? = if (picturePendingUntil != null) null else rendererPlayerOrNull()

    /**
     * When a video is started fresh, the view is bound only once the player is already READY and playing (or after
     * [HOLD_MAX_MS]). On the TV a decoder that is created with the full-screen surface already attached shows black
     * while the sound plays, yet the same video shows correctly when the surface is handed to a decoder that is
     * already running (expanding the mini-player, or Back to it). This makes a fresh start follow the working path.
     */
    private var picturePendingUntil: Long? = null

    /** Called by the full-screen player just before it starts a new video: unbind now, bind when playing. */
    fun holdPicture() {
        // A running video decoder can move to the new video without letting go of the screen. Holding here would
        // freeze the old frame and start the new sound without its picture. The hold is only for a fresh start.
        val c = controller
        if (c != null && c.playbackState == Player.STATE_READY &&
            c.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
        ) {
            frameWatchdog.reset()
            PlaybackLog.ui("surface", "no hold, video decoder already running")
            return
        }
        if (realtek) {
            // Holding would start the decoder without a screen and move it to the screen afterwards.
            frameWatchdog.reset()
            PlaybackLog.ui("surface", "no hold, decoder starts on the screen")
            return
        }
        picturePendingUntil = SystemClock.elapsedRealtime() + HOLD_MAX_MS
        surface.current?.player = null
        handover.abandon()?.player = null
        HipoPlaybackService.renderedFrame.value = null
        frameWatchdog.reset()
        PlaybackLog.ui("surface", "hold until playing")
    }

    private fun releasePictureIfReady(c: MediaController, now: Long) {
        val until = picturePendingUntil ?: return
        val playingNow = c.playbackState == Player.STATE_READY && c.isPlaying
        if (!playingNow && now < until) return
        picturePendingUntil = null
        pictureKick.reset()
        PlaybackLog.ui("surface", "release hold", "playing=$playingNow")
        surfaceGivenAt = now
        ensureRendererBound()
        surface.current?.let { renderRecovery.onSurfaceChanged() }
    }

    private fun rendererPlayerOrNull(): Player? =
        // Never the controller: a view bound through it sends its surface clear over IPC, and a late clear
        // would blank the picture of the direct binding that replaced it. No service yet means nothing to draw;
        // the connection callback binds the view as soon as the service exists.
        HipoPlaybackService.rendererPlayer()

    /** Re-points the owning view if the player it should draw from changed (service restarted, controller replaced). */
    private fun ensureRendererBound() {
        val view = surface.current ?: return
        if (handover.isAwaiting(view)) return // its surface does not exist yet; completeHandover binds it
        val want = desiredPlayer()
        if (view.player !== want) {
            PlaybackLog.ui("surface", "rebind", "view=${System.identityHashCode(view)} to=${if (want == null) "none" else want::class.java.simpleName}")
            view.player = want
            renderRecovery.onSurfaceChanged()
            frameWatchdog.reset()
        }
    }
    private val disconnect = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) = lostConnection()
    }

    /** Connects now if not connected. Safe to call from any screen, any number of times. */
    fun connect() {
        wantConnected = true
        ensureConnected()
    }

    /**
     * Runs [block] once connected, connecting first if needed. [onFailure] runs instead if the
     * service cannot be reached after every retry, so a screen waiting for the player never waits forever.
     */
    fun withController(onFailure: () -> Unit = {}, block: (MediaController) -> Unit) {
        controller?.takeIf { it.isConnected }?.let { return block(it) }
        waiting += Waiter(block, onFailure)
        connect()
    }

    private fun ensureConnected() {
        if (future != null) return
        val token = SessionToken(app, ComponentName(app, HipoPlaybackService::class.java))
        val connecting = MediaController.Builder(app, token).setListener(disconnect).buildAsync()
        future = connecting
        setConnection(Connection.CONNECTING)
        PlaybackLog.ui("manager", "connecting", "attempt=$reconnectAttempt")
        connecting.addListener({
            // A shutdown or a newer connection attempt may have replaced this one while it was pending.
            if (future !== connecting) return@addListener
            try {
                val c = connecting.get()
                controller = c
                c.addListener(listener)
                reconnectAttempt = 0
                setConnection(Connection.CONNECTED)
                PlaybackLog.ui("manager", "connected", "items=${c.mediaItemCount} media=${c.currentMediaItem?.mediaId} pos=${c.currentPosition}")
                ensureRendererBound()
                refresh()
                val run = waiting.toList()
                waiting.clear()
                run.forEach { it.block(c) }
            } catch (e: java.util.concurrent.ExecutionException) {
                Log.w(TAG, "Cannot connect to playback service", e)
                future = null
                retryOrGiveUp()
            } catch (e: java.util.concurrent.CancellationException) {
                Log.w(TAG, "Connection to playback service cancelled", e)
                future = null
                retryOrGiveUp()
            }
        }, ContextCompat.getMainExecutor(app))
    }

    private fun retryOrGiveUp() {
        val delay = ReconnectPolicy.delayMs(reconnectAttempt)
        if (!wantConnected) {
            failWaiters()
            return
        }
        if (delay == null) {
            PlaybackLog.ui("manager", "gave up connecting", "attempts=$reconnectAttempt")
            setConnection(Connection.FAILED)
            reconnectAttempt = 0
            failWaiters()
            return
        }
        reconnectAttempt++
        PlaybackLog.ui("manager", "retry in ${delay}ms", "attempt=$reconnectAttempt")
        val task = Runnable {
            reconnect = null
            if (wantConnected) ensureConnected()
        }
        reconnect = task
        handler.postDelayed(task, delay)
    }

    private fun failWaiters() {
        val failed = waiting.toList()
        waiting.clear()
        failed.forEach { it.onFailure() }
    }

    /** The session went away. Keep what the screen last knew, mark it disconnected, and reconnect to the same session. */
    private fun lostConnection() {
        PlaybackLog.ui("manager", "disconnected")
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
        // The picture does not depend on the controller: a view bound to the session's own player keeps drawing
        // while the controller reconnects. Only a view that had no direct handle is left without a player.
        ensureRendererBound()
        setConnection(Connection.DISCONNECTED)
        _state.value = _state.value.copy(connection = Connection.DISCONNECTED)
        if (wantConnected) retryOrGiveUp()
    }

    private fun setConnection(c: Connection) {
        _connection.value = c
        if (_state.value.connection != c) _state.value = _state.value.copy(connection = c)
    }

    /**
     * Gives [view] the video surface. Any other view is detached first, so two views never compete.
     * On a Realtek device a running video that moves to another view gets a new decoder; [freshDecoder] asks for
     * one even when no other view held the surface.
     */
    fun attach(view: PlayerView, freshDecoder: Boolean = false) {
        val want = desiredPlayer()
        if (surface.current === view && want != null && view.player === want) return // already bound: nothing to redo
        pictureKick.reset()
        freshlyBound = null
        val previous = surface.acquire(view)
        // A second call for the same view must not forget what the first one asked for.
        if (freshDecoder || (previous != null && previous !== view)) freshDecoderFor = view
        else if (freshDecoderFor !== view) freshDecoderFor = null
        surfaceGivenAt = SystemClock.elapsedRealtime()
        // A new surface must show its own first frame; a frame drawn on the old one proves nothing about this one.
        HipoPlaybackService.renderedFrame.value = null
        frameWatchdog.reset()
        renderRecovery.onSurfaceChanged()
        logSurfaceOnce(view)
        // The new view takes the player first and the old one lets go after: letting go first clears the video
        // output and the decoder with it. A surface that does not exist yet is waited for, see [SurfaceHandover].
        val plan = handover.begin(view, previous, surfaceValid = hasValidSurface(view), hasPlayer = want != null)
        if (plan.bindNow) view.player = desiredPlayer()
        plan.release.forEach { it.player = null }
        PlaybackLog.ui(
            "surface", "attach",
            "view=${System.identityHashCode(view)} replaced=${previous?.let { System.identityHashCode(it) }} " +
                "bound=${view.player?.let { it::class.java.simpleName } ?: "none"} waiting=${handover.isAwaiting(view)} " +
                "connected=${controller != null} media=${controller?.currentMediaItem?.mediaId} pos=${controller?.currentPosition}",
        )
        restartDecoderIfAsked(view)
    }

    /** Switching the video renderer off and on makes a new decoder on the surface [view] now has. */
    private fun restartDecoderIfAsked(view: PlayerView) {
        if (freshDecoderFor !== view || view.player == null) return
        freshDecoderFor = null
        val c = controller ?: return
        if (!realtek) return
        if (c.playbackState != Player.STATE_READY) return
        if (c.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }) return
        HipoPlaybackService.renderedFrame.value = null
        frameWatchdog.reset()
        videoOffSince = SystemClock.elapsedRealtime()
        c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .build()
        PlaybackLog.ui("surface", "new decoder", "view=${System.identityHashCode(view)}")
    }

    /** A SurfaceView that is not created yet (or already destroyed) cannot take a decoder; anything else is bound as before. */
    private fun hasValidSurface(view: PlayerView): Boolean {
        val sv = view.videoSurfaceView as? SurfaceView ?: return true
        return sv.holder.surface?.isValid == true
    }

    /** The waiting view's surface exists now: bind it, and only then let the old view go. True when it bound. */
    private fun completeHandover(view: PlayerView): Boolean {
        val plan = handover.complete(view, surface.current) ?: return false
        surfaceGivenAt = SystemClock.elapsedRealtime()
        if (plan.bindNow) {
            view.player = desiredPlayer()
            HipoPlaybackService.renderedFrame.value = null
            frameWatchdog.reset()
            renderRecovery.onSurfaceChanged()
        }
        plan.release.forEach { it.player = null }
        PlaybackLog.ui(
            "surface", "handover complete",
            "view=${System.identityHashCode(view)} bound=${view.player?.let { it::class.java.simpleName } ?: "none"}",
        )
        restartDecoderIfAsked(view)
        return plan.bindNow
    }

    /** Gives [view]'s player binding a clean start: let go, then bind again. The queue and position are untouched. */
    private fun rebind(view: PlayerView, why: String) {
        if (handover.isAwaiting(view)) return
        view.player = null
        view.player = desiredPlayer()
        HipoPlaybackService.renderedFrame.value = null
        frameWatchdog.reset()
        renderRecovery.onSurfaceChanged()
        PlaybackLog.ui("surface", "rebind ($why)", "view=${System.identityHashCode(view)} bound=${view.player != null}")
    }

    /** The owner's real surface was just created (first show, a dialog or window change). Make sure the player draws on it. */
    fun onSurfaceReady(view: PlayerView) {
        if (surface.current !== view || desiredPlayer() == null) return
        if (completeHandover(view)) return
        if (freshlyBound === view) { // the shared callback bound it a moment ago; rebinding now would drop the decoder again
            freshlyBound = null
            return
        }
        rebind(view, "surface created")
    }

    /**
     * If a video plays with a picture expected and no frame came, rebind once. Never sooner than [KICK_GRACE_MS]
     * after the surface was handed over: on a TCL TV (Realtek, 4K AV1) taking the surface away from a decoder that
     * had just received it froze the video five seconds later.
     */
    fun ensurePicture(view: PlayerView) {
        // Taking the surface away and giving it back is the move that froze the Realtek decoder.
        if (surface.current !== view || realtek) return
        val wait = surfaceGivenAt + KICK_GRACE_MS - SystemClock.elapsedRealtime()
        if (wait > 0) {
            view.postDelayed({ ensurePicture(view) }, wait)
            return
        }
        val s = _state.value
        val expected = s.playing && !s.buffering && s.hasVideoTrack && s.videoSelected
        if (pictureKick.shouldKick(s.mediaId, expected, HipoPlaybackService.renderedFrame.value)) rebind(view, "no first frame")
    }

    /** Lets go of the surface, but only if [view] still owns it: a late detach must not blank a newer owner. */
    fun detach(view: PlayerView) {
        val owned = surface.release(view)
        if (owned) {
            view.player = null
            handover.abandon()?.player = null
        }
        PlaybackLog.ui(
            "surface", if (owned) "detach" else "detach ignored (stale)",
            "view=${System.identityHashCode(view)} pos=${controller?.currentPosition}",
        )
    }

    /** Surface create/destroy are logged once per view, so a black picture can be traced to a destroyed surface. */
    private fun logSurfaceOnce(view: PlayerView) {
        val sv = view.videoSurfaceView as? SurfaceView ?: return
        if (loggedSurfaces.put(sv, true) != null) return
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                PlaybackLog.ui("surface", "created", "view=${System.identityHashCode(view)}")
                if (completeHandover(view)) freshlyBound = view
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) =
                PlaybackLog.ui("surface", "changed", "view=${System.identityHashCode(view)} ${width}x$height")

            override fun surfaceDestroyed(holder: SurfaceHolder) =
                PlaybackLog.ui("surface", "destroyed", "view=${System.identityHashCode(view)}")
        })
    }

    /**
     * True while a session holds, or is about to hold, a video decoder: it has a video track, or it is
     * still loading and does not know yet. TV boxes have few hardware decoders, and a preview taking one
     * while the player opens a file is a way to get a load that never finishes. Audio-only sessions are fine.
     */
    fun isPlayingVideoPicture(): Boolean {
        val s = _state.value
        return s.active && (s.hasVideoTrack || s.buffering)
    }

    fun refresh() {
        ensureRendererBound()
        val c = controller?.takeIf { it.isConnected }
        if (c == null) {
            // Not connected: keep the last known information. It is still true of the session; only freshness is lost.
            if (_state.value.connection != _connection.value) _state.value = _state.value.copy(connection = _connection.value)
            return
        }
        val now = SystemClock.elapsedRealtime()
        releasePictureIfReady(c, now)
        val base = PlaybackState.from(snapshot(c))
        restoreVideoRenderer(c, base, now)
        val gaveUp = base.mediaId.isNotEmpty() && HipoPlaybackService.gaveUp.value == base.mediaId
        val stalled = watchdog.stalled(base.buffering, now) || gaveUp
        // A picture is expected only while a view holds the surface; background playback draws nothing, and that is fine.
        val surfaceHeld = surface.current?.player != null
        val frameRendered = base.mediaId.isNotEmpty() && HipoPlaybackService.renderedFrame.value == base.mediaId
        val timedOut = frameWatchdog.missing(
            mediaId = base.mediaId,
            shouldShowPicture = base.playing && !base.buffering && base.hasVideoTrack && base.videoSelected && surfaceHeld,
            frameRenderedFor = HipoPlaybackService.renderedFrame.value,
            nowMs = now,
        )
        val codec = HipoPlaybackService.codecError.value?.takeIf { it.mediaId == base.mediaId }
        val pipeline = VideoPipeline.classify(
            VideoPipelineInput(
                active = base.active,
                tracksKnown = c.playbackState == Player.STATE_READY,
                fileHasPicture = c.currentMediaItem?.mediaMetadata?.extras?.getBoolean(HipoPlaybackService.EXTRA_HAS_PICTURE, true) ?: true,
                hasVideoTrack = base.hasVideoTrack,
                videoTrackSupported = c.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.isSupported },
                videoSelected = base.videoSelected,
                surfaceHeld = surfaceHeld,
                frameRendered = frameRendered,
                frameTimedOut = timedOut,
                codecErrorBeforeFrame = codec != null && !codec.afterFirstFrame,
                codecErrorAfterFrame = codec?.afterFirstFrame == true,
            ),
        )
        if (pipeline != _state.value.pipeline) diag("pipeline", c, "state=$pipeline")
        if (frameRendered && surfaceHeld) {
            renderRecovery.onHealthy()?.let { diag("recovered", c, "by=$it") }
        } else {
            renderRecovery.next(base.mediaId, pipeline, now)?.let { runRenderStep(c, it, pipeline, now) }
        }
        val recoverable = pipeline in RECOVERABLE
        val failed = recoverable && renderRecovery.exhausted
        _state.value = base.copy(
            connection = _connection.value,
            loadingStalled = stalled,
            pictureMissing = failed,
            recoveringPicture = recoverable && !failed,
            pipeline = pipeline,
        )
    }

    /**
     * One answer to a picture that did not appear, chosen by what is actually wrong ([pipeline]). Everything keeps
     * the queue, the current item and playWhenReady: nothing here replaces items or presses play.
     */
    private fun runRenderStep(c: MediaController, step: RenderStep, pipeline: VideoPipelineState, now: Long) {
        val index = c.currentMediaItemIndex
        val position = c.currentPosition.coerceAtLeast(0)
        diag("recovery", c, "step=$step cause=$pipeline")
        if (step != RenderStep.GIVE_UP) HipoPlaybackService.renderedFrame.value = null
        when (step) {
            // Moving the surface froze the Realtek decoder, so there a new decoder is made instead.
            RenderStep.REATTACH_SURFACE -> if (realtek) {
                c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
                videoOffSince = now
            } else surface.current?.takeUnless { handover.isAwaiting(it) }?.let { view ->
                view.player = null
                view.player = desiredPlayer()
            }
            RenderStep.RESYNC_DECODER -> c.seekTo(position)
            RenderStep.RESET_VIDEO_RENDERER -> {
                c.trackSelectionParameters = c.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
                videoOffSince = now
            }
            RenderStep.REOPEN_SOURCE -> {
                c.stop()
                c.seekTo(index, position)
                c.prepare()
            }
            RenderStep.GIVE_UP -> Unit
        }
    }

    /** Switches the video renderer back on after a reset. It must never stay off, whatever else happens. */
    private fun restoreVideoRenderer(c: MediaController, base: PlaybackState, now: Long) {
        val since = videoOffSince ?: return
        val off = C.TRACK_TYPE_VIDEO in c.trackSelectionParameters.disabledTrackTypes
        if (off && (!base.videoSelected || now - since >= RENDERER_OFF_MAX_MS)) {
            c.trackSelectionParameters = c.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false).build()
            diag("recovery", c, "video renderer on again")
            videoOffSince = null
        } else if (!off) {
            videoOffSince = null
        }
    }

    /** One structured line: everything needed to tell surface, decoder, track and source problems apart on a real TV. */
    private fun diag(event: String, c: MediaController?, extra: String = "") {
        val view = surface.current
        PlaybackLog.ui(
            "render", event,
            "media=${c?.currentMediaItem?.mediaId} index=${c?.currentMediaItemIndex} pos=${c?.currentPosition} " +
                "state=${c?.let { HipoPlaybackService.stateName(it.playbackState) }} playWhenReady=${c?.playWhenReady} " +
                "track=${c?.let(::selectedVideoTrack) ?: "none"} decoder=${HipoPlaybackService.lastDecoder} " +
                "surface=${view?.let { System.identityHashCode(it) }} bound=${view?.player?.let { it::class.java.simpleName } ?: "none"} " +
                "connection=${_connection.value} recoveryStep=${renderRecovery.lastStep} $extra",
        )
    }

    private fun selectedVideoTrack(p: Player): String =
        p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
            ?.let { "${it.width}x${it.height} ${it.sampleMimeType}" } ?: "none"

    private fun snapshot(p: Player): PlayerSnapshot {
        val videoGroups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        return snapshotOf(p, hasVideoTrack = videoGroups.isNotEmpty(), videoSelected = videoGroups.any { it.isSelected })
    }

    private fun snapshotOf(p: Player, hasVideoTrack: Boolean, videoSelected: Boolean) = PlayerSnapshot(
        mediaId = p.currentMediaItem?.mediaId,
        title = p.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty(),
        count = p.mediaItemCount,
        index = p.currentMediaItemIndex,
        playWhenReady = p.playWhenReady,
        playbackState = p.playbackState,
        positionMs = p.currentPosition,
        durationMs = p.duration.takeIf { it > 0 } ?: 0,
        hasNext = p.hasNextMediaItem(),
        hasPrevious = p.hasPreviousMediaItem(),
        repeatMode = p.repeatMode,
        shuffle = p.shuffleModeEnabled,
        speed = p.playbackParameters.speed,
        error = p.playerError?.errorCodeName,
        hasVideoTrack = hasVideoTrack,
        videoSelected = videoSelected,
    )

    fun queueIds(c: MediaController): List<String> = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }

    /** True when the session is idle, finished, failed or stuck loading: not something to attach to. */
    fun isUnhealthy(c: Player): Boolean =
        c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED ||
            c.playerError != null || _state.value.loadingStalled || _state.value.pictureMissing

    /**
     * A real retry for a failed or stuck load. prepare() alone does nothing on a player that is already
     * "preparing", so the source is closed first (stop keeps the queue and the position) and opened again.
     */
    fun retry(source: String = "ui") {
        val c = controller?.takeIf { it.isConnected } ?: return
        PlaybackLog.command(source, "retry", "stop + prepare + play at ${c.currentPosition}")
        watchdog.reset()
        frameWatchdog.reset()
        renderRecovery.reset()
        HipoPlaybackService.userRetry()
        HipoPlaybackService.renderedFrame.value = null
        c.stop()
        c.prepare()
        c.play()
    }

    fun togglePlayPause(source: String = "ui") {
        val c = controller ?: return
        when {
            c.playbackState == Player.STATE_ENDED -> {
                PlaybackLog.command(source, "seekTo", "0 (restart after end)")
                c.seekTo(0); c.play()
            }
            c.playerError != null || _state.value.loadingStalled || _state.value.pictureMissing -> retry(source)
            c.playWhenReady && c.playerError == null -> {
                PlaybackLog.command(source, "pause", "user toggle")
                c.pause()
            }
            else -> {
                // Also the retry for a stalled load or an error: prepare() only acts when the player is idle.
                PlaybackLog.command(source, "play", "state=${HipoPlaybackService.stateName(c.playbackState)}")
                HipoPlaybackService.userRetry()
                c.prepare(); c.play()
            }
        }
    }

    fun next(source: String = "ui") {
        val c = controller ?: return
        if (c.hasNextMediaItem()) {
            PlaybackLog.command(source, "seekToNextMediaItem")
            c.seekToNextMediaItem(); c.prepare()
        }
    }

    fun previous(source: String = "ui") {
        val c = controller ?: return
        PlaybackLog.command(source, if (c.hasPreviousMediaItem()) "seekToPreviousMediaItem" else "seekTo", "0")
        if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem() else c.seekTo(0)
        c.prepare()
    }

    fun pause(source: String = "ui") {
        PlaybackLog.command(source, "pause")
        controller?.pause()
    }

    /**
     * Ends playback for good. This is the explicit Exit and the mini-player's close button, and nothing
     * else: Android HOME, Back and navigation never reach it. It follows [ExitPolicy.explicitExit].
     *
     * The service does the stopping itself (stop, clear the queue, forget the saved queue, remove the
     * notification, stop itself and release the player in onDestroy), so no command can arrive late
     * and undo it. Then this connection is released and nothing reconnects.
     */
    fun shutdown(source: String = "exit") {
        PlaybackLog.command(source, "shutdown")
        wantConnected = false
        reconnect?.let { handler.removeCallbacks(it) }
        reconnect = null
        // The view lets go of the player before the service releases it.
        surface.current?.player = null
        handover.abandon()?.player = null
        renderRecovery.reset()
        pictureKick.reset()
        picturePendingUntil = null
        videoOffSince = null
        HipoPlaybackService.shutdown(app)
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
        failWaiters()
        app.stopService(Intent(app, HipoPlaybackService::class.java))
        setConnection(Connection.DISCONNECTED)
        _state.value = PlaybackState()
    }

    /** Same as [shutdown]; the name the mini-player's close button uses. */
    fun stop() = shutdown("stop")

    /** Called when a drive was plugged back in: whatever the player learned about the old state is forgotten and a failed load is retried. */
    fun onStorageReconnected() {
        PlaybackLog.ui("manager", "storage reconnected")
        PlaybackSources.resetChoices()
        HipoPlaybackService.userRetry()
        val s = _state.value
        if (s.active && (s.error != null || s.loadingStalled)) retry("storage reconnected")
    }

    private companion object {
        const val TAG = "HipoPlayback"
        const val RENDERER_OFF_MAX_MS = 1_500L
        const val KICK_GRACE_MS = 4_000L
        const val HOLD_MAX_MS = 4_000L
        val RECOVERABLE = setOf(
            VideoPipelineState.NO_FRAME_WITH_SURFACE, VideoPipelineState.TRACK_NOT_SELECTED,
            VideoPipelineState.DECODER_INIT_FAILED, VideoPipelineState.DECODER_FAILED_AFTER_START,
        )
    }
}
