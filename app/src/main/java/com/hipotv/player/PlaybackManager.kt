@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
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
    private var owner: PlayerView? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }
    private val disconnect = object : MediaController.Listener {
        override fun onDisconnected(controller: MediaController) = reset()
    }

    /** Runs [block] once connected, connecting first if needed. */
    fun withController(block: (MediaController) -> Unit) {
        controller?.let { return block(it) }
        waiting += block
        if (future != null) return
        val token = SessionToken(app, ComponentName(app, HipoPlaybackService::class.java))
        val connecting = MediaController.Builder(app, token).setListener(disconnect).buildAsync()
        future = connecting
        connecting.addListener({
            try {
                val c = connecting.get()
                controller = c
                c.addListener(listener)
                owner?.player = c
                refresh()
                val run = waiting.toList()
                waiting.clear()
                run.forEach { it(c) }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot connect to playback service", e)
                future = null
                waiting.clear()
            }
        }, ContextCompat.getMainExecutor(app))
    }

    /** Gives [view] the video surface. Any other view is detached first, so two views never compete. */
    fun attach(view: PlayerView) {
        if (owner !== view) owner?.player = null
        owner = view
        view.player = controller
    }

    fun detach(view: PlayerView) {
        if (owner === view) {
            view.player = null
            owner = null
        }
    }

    fun refresh() {
        _state.value = PlaybackState.from(controller?.let(::snapshot))
    }

    private fun snapshot(p: Player) = PlayerSnapshot(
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
        owner?.player = null
        _state.value = PlaybackState()
    }

    private companion object {
        const val TAG = "HipoPlayback"
    }
}
