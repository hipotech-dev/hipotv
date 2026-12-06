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

    /** The one view that currently shows the video. Setting a new owner takes the surface from the old one. */
    private val surface = SurfaceOwner<PlayerView>()
    private val loggedSurfaces = WeakHashMap<SurfaceView, Boolean>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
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
                surface.current?.player = c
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
        surface.current?.player = null
        setConnection(Connection.DISCONNECTED)
        _state.value = _state.value.copy(connection = Connection.DISCONNECTED)
        if (wantConnected) retryOrGiveUp()
    }

    private fun setConnection(c: Connection) {
        _connection.value = c
        if (_state.value.connection != c) _state.value = _state.value.copy(connection = c)
    }

    /** Gives [view] the video surface. Any other view is detached first, so two views never compete. */
    fun attach(view: PlayerView) {
        val previous = surface.acquire(view)
        previous?.player = null
        // A new surface must show its own first frame; a frame drawn on the old one proves nothing about this one.
        HipoPlaybackService.renderedFrame.value = null
        frameWatchdog.reset()
        view.player = controller?.takeIf { it.isConnected }
        logSurfaceOnce(view)
        PlaybackLog.ui(
            "surface", "attach",
            "view=${System.identityHashCode(view)} replaced=${previous?.let { System.identityHashCode(it) }} " +
                "connected=${controller != null} media=${controller?.currentMediaItem?.mediaId} pos=${controller?.currentPosition}",
        )
    }

    /** Lets go of the surface, but only if [view] still owns it: a late detach must not blank a newer owner. */
    fun detach(view: PlayerView) {
        val owned = surface.release(view)
        if (owned) view.player = null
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
            override fun surfaceCreated(holder: SurfaceHolder) =
                PlaybackLog.ui("surface", "created", "view=${System.identityHashCode(view)}")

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
        val c = controller?.takeIf { it.isConnected }
        if (c == null) {
            // Not connected: keep the last known information. It is still true of the session; only freshness is lost.
            if (_state.value.connection != _connection.value) _state.value = _state.value.copy(connection = _connection.value)
            return
        }
        val base = PlaybackState.from(snapshot(c))
        val now = SystemClock.elapsedRealtime()
        val gaveUp = base.mediaId.isNotEmpty() && HipoPlaybackService.gaveUp.value == base.mediaId
        val stalled = watchdog.stalled(base.buffering, now) || gaveUp
        // A picture is expected only while a view holds the surface; background playback draws nothing, and that is fine.
        val surfaceHeld = surface.current?.player != null
        val noPicture = frameWatchdog.missing(
            mediaId = base.mediaId,
            shouldShowPicture = base.playing && !base.buffering && base.hasVideoTrack && base.videoSelected && surfaceHeld,
            frameRenderedFor = HipoPlaybackService.renderedFrame.value,
            nowMs = now,
        )
        if (noPicture && !_state.value.pictureMissing) {
            PlaybackLog.ui("playback", "no picture", "media=${base.mediaId} playing with a video track selected but no frame rendered")
        }
        _state.value = base.copy(connection = _connection.value, loadingStalled = stalled, pictureMissing = noPicture)
    }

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
        HipoPlaybackService.shutdown(app)
        surface.current?.player = null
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

    private companion object {
        const val TAG = "HipoPlayback"
    }
}
