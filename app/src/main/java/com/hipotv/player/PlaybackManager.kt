@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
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
 */
class PlaybackManager(private val app: Application) {
    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    var controller: MediaController? = null
        private set
    private var future: ListenableFuture<MediaController>? = null
    private val waiting = ArrayList<(MediaController) -> Unit>()

    /** The one view that currently shows the video. Setting a new owner takes the surface from the old one. */
    private val surface = SurfaceOwner<PlayerView>()
    private val failures = ArrayList<() -> Unit>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }
    private val disconnect = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) = reset()
    }

    /**
     * Runs [block] once connected, connecting first if needed. [onFailure] runs instead if the
     * service cannot be reached, so a screen waiting for the player never waits forever.
     */
    fun withController(onFailure: () -> Unit = {}, block: (MediaController) -> Unit) {
        controller?.let { return block(it) }
        waiting += block
        failures += onFailure
        if (future != null) return
        val token = SessionToken(app, ComponentName(app, HipoPlaybackService::class.java))
        val connecting = MediaController.Builder(app, token).setListener(disconnect).buildAsync()
        future = connecting
        connecting.addListener({
            try {
                val c = connecting.get()
                controller = c
                c.addListener(listener)
                surface.current?.player = c
                refresh()
                val run = waiting.toList()
                waiting.clear()
                failures.clear()
                run.forEach { it(c) }
            } catch (e: java.util.concurrent.ExecutionException) {
                // The service refused or died while connecting. Tell every waiter instead of leaving them hanging.
                Log.w(TAG, "Cannot connect to playback service", e)
                future = null
                waiting.clear()
                val failed = failures.toList()
                failures.clear()
                failed.forEach { it() }
            } catch (e: java.util.concurrent.CancellationException) {
                Log.w(TAG, "Connection to playback service cancelled", e)
                future = null
                waiting.clear()
                failures.clear()
            }
        }, ContextCompat.getMainExecutor(app))
    }

    /** Gives [view] the video surface. Any other view is detached first, so two views never compete. */
    fun attach(view: PlayerView) {
        surface.acquire(view)?.player = null
        view.player = controller
        nudgeFrame()
    }

    /** Lets go of the surface, but only if [view] still owns it: a late detach must not blank a newer owner. */
    fun detach(view: PlayerView) {
        if (surface.release(view)) view.player = null
    }

    /**
     * A paused video shown on a brand-new surface can stay black until the next frame is decoded.
     * Seeking to the current position makes the player draw it again. Needs device verification.
     */
    private fun nudgeFrame() {
        val c = controller ?: return
        if (c.playbackState == Player.STATE_READY && !c.playWhenReady && c.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            c.seekTo(c.currentPosition)
        }
    }

    fun refresh() {
        _state.value = PlaybackState.from(controller?.let(::snapshot))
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

    fun togglePlayPause() {
        val c = controller ?: return
        when {
            c.playbackState == Player.STATE_ENDED -> { c.seekTo(0); c.play() }
            c.playWhenReady && c.playerError == null -> c.pause()
            else -> { c.prepare(); c.play() }
        }
    }

    fun next() {
        val c = controller ?: return
        if (c.hasNextMediaItem()) { c.seekToNextMediaItem(); c.prepare() }
    }

    fun previous() {
        val c = controller ?: return
        if (c.hasPreviousMediaItem()) c.seekToPreviousMediaItem() else c.seekTo(0)
        c.prepare()
    }

    fun pause() {
        controller?.pause()
    }

    /** Ends playback for good: clears the queue, disconnects and lets the service release the player. */
    fun stop() {
        controller?.run {
            // Pausing first makes the service save the position before the queue is cleared.
            pause()
            stop()
            clearMediaItems()
        }
        reset()
        app.stopService(Intent(app, HipoPlaybackService::class.java))
    }

    private fun reset() {
        future?.let { MediaController.releaseFuture(it) }
        future = null
        controller = null
        waiting.clear()
        failures.clear()
        surface.current?.player = null
        _state.value = PlaybackState()
    }

    private companion object {
        const val TAG = "HipoPlayback"
    }
}
