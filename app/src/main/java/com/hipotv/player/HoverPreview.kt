@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout

/**
 * The Android side of the card preview. The decisions (which card, when, what is stale) live in
 * [PreviewCoordinator], which is tested without a device. This class only plays what it is told to.
 *
 * Ownership rules:
 *  - One preview ExoPlayer, created on first use and reused for every card. It is never the playback
 *    session's player, never takes audio focus, and never touches the system volume, so a preview cannot
 *    pause, reset, duck or release the main session.
 *  - Between cards the player is stopped (its decoder is freed) but kept. It is released after
 *    [IDLE_RELEASE_MS] without a preview, and whenever the screen goes to the background.
 *  - Only the card named by [activeId] draws the picture, on one TextureView at a time.
 *  - Sound is a property of this player only, and is off while the main session is playing.
 */
@Stable
class HoverPreview(
    private val context: Context,
    /** True while the main session has video or is loading. A second video decoder is not started then. */
    private val mainShowsPicture: () -> Boolean,
    /** True while the main session is producing sound. Preview audio stays off then so two sources never overlap. */
    private val mainIsPlaying: () -> Boolean,
) : PreviewEngine {
    /** Id of the video whose clip is loading or playing, or null. */
    var activeId by mutableStateOf<String?>(null)
        private set

    /** True once the first frame has been drawn, which is when the clip fades in over the still. */
    var ready by mutableStateOf(false)
        private set

    var player by mutableStateOf<ExoPlayer?>(null)
        private set

    var videoAspect by mutableFloatStateOf(16f / 9f)
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val scheduler = object : PreviewScheduler {
        override fun postDelayed(delayMs: Long, block: () -> Unit): () -> Unit {
            val r = Runnable { block() }
            handler.postDelayed(r, delayMs)
            return { handler.removeCallbacks(r) }
        }
    }

    private var focusedVideo: Video? = null
    private var playingVideoId: String? = null
    private var playingToken = 0L
    private val releaseIdle = Runnable { releasePlayer("idle") }

    private val coordinator = PreviewCoordinator(
        scheduler = scheduler,
        engine = this,
        focusDelayMs = { HipoSettings.previewDelayMs },
        soundOn = { previewSoundWanted() },
        enabled = { HipoSettings.previewAutoplay.value },
        allowed = { !mainShowsPicture() },
    ).also { it.onChange = { sync(it) } }

    private fun previewSoundWanted() = HipoSettings.previewSound.value && !mainIsPlaying()

    private fun sync(c: PreviewCoordinator) {
        activeId = c.activeId
        ready = c.phase == PreviewPhase.READY
    }

    // --- What the cards call ---

    fun onFocus(video: Video) {
        focusedVideo = video
        coordinator.onFocus(video.id)
    }

    /** Called by the card losing focus. Ignored if focus has already moved on to a newer card. */
    fun onBlur(videoId: String) = coordinator.onBlur(videoId)

    /** OK was pressed on [videoId]: the preview ends before the player opens. */
    fun onOpen(videoId: String) = coordinator.onOpen(videoId)

    fun onItemInvalid(videoId: String) = coordinator.onItemInvalid(videoId)

    /** A preview setting changed. Reaches a running clip at once. */
    fun onSettingsChanged() = coordinator.onSettingsChanged()

    /** Stops the clip but keeps the player for the next card. */
    fun stop(reason: String = "stop") = coordinator.stop(reason)

    /** The browsing screen is leaving: stop and free the player and its decoder. */
    fun shutdown(reason: String) {
        coordinator.stop(reason)
        releasePlayer(reason)
    }

    // --- PreviewEngine ---

    override fun play(videoId: String, token: Long, withSound: Boolean) {
        val video = focusedVideo?.takeIf { it.id == videoId } ?: return coordinator.onError(token, "no video for $videoId")
        handler.removeCallbacks(releaseIdle)
        val p = player ?: createPlayer().also { player = it }
        playingVideoId = videoId
        playingToken = token
        videoAspect = 16f / 9f
        applySound(p, withSound)
        val clipMs = HipoSettings.previewLengthMs
        val startMs = Rules.previewClipStart(video.position, video.duration, clipMs)
        p.setMediaItem(
            MediaItem.Builder()
                .setMediaId(video.id)
                .setUri(Uri.parse(video.uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs)
                        .setEndPositionMs(startMs + clipMs)
                        .build(),
                )
                .build(),
        )
        // The clip plays once and stops (see onPlaybackStateChanged); a preview never runs for ever.
        p.repeatMode = Player.REPEAT_MODE_OFF
        p.playWhenReady = true
        p.prepare()
        PlaybackLog.command("preview", "prepare", "media=$videoId token=$token sound=$withSound")
    }

    override fun stopPlayback() {
        val p = player ?: return
        PlaybackLog.command("preview", "stop", "media=$playingVideoId")
        playingVideoId = null
        p.playWhenReady = false
        p.stop()
        p.clearMediaItems()
        handler.removeCallbacks(releaseIdle)
        handler.postDelayed(releaseIdle, IDLE_RELEASE_MS)
    }

    override fun setSound(withSound: Boolean) {
        player?.let { applySound(it, previewSoundWanted()) }
    }

    private fun applySound(p: ExoPlayer, withSound: Boolean) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !withSound)
            .build()
        // Player-level gain only. The system and session volume are never touched.
        p.volume = if (withSound) PREVIEW_VOLUME else 0f
    }

    private fun createPlayer(): ExoPlayer {
        // The same source rules as the main player (direct file path first, content resolver as the fallback), so a
        // file that plays also previews, and one that needs the fallback is not previewed through the slow route.
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(PlaybackSources.dataSourceFactory(context)))
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(2000, 6000, 500, 1000).build())
            // false: a preview must never pause or duck what the viewer is already listening to.
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                false,
            )
            .build()
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMaxVideoSizeSd().build()
        p.addListener(object : Player.Listener {
            // Events can arrive late for a clip that was already replaced; only the clip we started counts.
            private fun current() = p.currentMediaItem?.mediaId == playingVideoId && playingVideoId != null

            override fun onRenderedFirstFrame() {
                if (current()) coordinator.onFirstFrame(playingToken)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (!current() || videoSize.width <= 0 || videoSize.height <= 0) return
                val turned = videoSize.unappliedRotationDegrees % 180 != 0
                val w = if (turned) videoSize.height.toFloat() else videoSize.width * videoSize.pixelWidthHeightRatio
                val h = if (turned) videoSize.width * videoSize.pixelWidthHeightRatio else videoSize.height.toFloat()
                videoAspect = w / h
            }

            override fun onPlayerError(error: PlaybackException) {
                if (current()) coordinator.onError(playingToken, error.errorCodeName)
            }

            override fun onPlaybackStateChanged(state: Int) {
                // The clip reached its end: stop and free the decoder. The card goes back to its still picture.
                if (state == Player.STATE_ENDED && current()) coordinator.stop("clip finished")
            }
        })
        PlaybackLog.ui("preview", "player created")
        return p
    }

    private fun releasePlayer(reason: String) {
        handler.removeCallbacks(releaseIdle)
        val old = player ?: return
        player = null
        playingVideoId = null
        PlaybackLog.ui("preview", "player released", reason)
        old.release()
    }

    companion object {
        /** Player-level volume for preview sound, when it is on. */
        const val PREVIEW_VOLUME = 0.5f

        /** A preview player with nothing to show is released after this long. */
        const val IDLE_RELEASE_MS = 30_000L
    }
}

/**
 * The picture of a running [HoverPreview]. It uses a TextureView, which, unlike the default video
 * surface, follows the card's scaling and rounded corners. Fades in when the first frame is ready.
 *
 * Only the card whose id is [HoverPreview.activeId] shows this, so one TextureView owns the player's
 * output at a time. ExoPlayer ignores a clear for a TextureView that is no longer the current one, so a
 * card that is removed after the next card attached cannot blank the new picture.
 */
@Composable
fun PreviewSurface(preview: HoverPreview, modifier: Modifier = Modifier) {
    val player = preview.player ?: return
    key(player) {
        val context = LocalContext.current
        val texture = remember { TextureView(context) }
        val frame = remember {
            AspectRatioFrameLayout(context).apply {
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                addView(
                    texture,
                    FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
                )
            }
        }
        val host = remember {
            FrameLayout(context).apply {
                clipChildren = true
                addView(
                    frame,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.CENTER,
                    ),
                )
            }
        }
        DisposableEffect(player) {
            player.setVideoTextureView(texture)
            PlaybackLog.ui("preview", "surface attached", "view=${System.identityHashCode(texture)}")
            onDispose {
                // The player may already be released, in which case this is a harmless no-op.
                runCatching { player.clearVideoTextureView(texture) }
                PlaybackLog.ui("preview", "surface detached", "view=${System.identityHashCode(texture)}")
            }
        }
        val fade by animateFloatAsState(
            if (preview.ready) 1f else 0f,
            tween(HipoSettings.animMs(260)),
            label = "previewFade",
        )
        AndroidView(
            factory = { host },
            update = { frame.setAspectRatio(preview.videoAspect) },
            modifier = modifier.graphicsLayer { alpha = fade },
        )
    }
}
