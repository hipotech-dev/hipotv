@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.content.Context
import android.net.Uri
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
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Plays a short, muted clip inside the card the remote is resting on.
 *
 * Rules it keeps, because a TV box has little memory and few hardware decoders:
 *  - Only one preview exists at any time. Moving focus releases the old player before a new one starts.
 *  - Nothing starts until focus has rested for [DELAY_MS], so scrolling past cards costs nothing.
 *  - [allowed] is asked at that moment; the caller refuses while real playback is queued.
 *  - Audio is off unless the user turned preview sound on, and the player never takes audio focus.
 *  - A video that fails once is not retried, and the card falls back to its animated still.
 */
@Stable
class HoverPreview(
    private val context: Context,
    private val scope: CoroutineScope,
    private val allowed: () -> Boolean,
) {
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

    private var job: Job? = null
    private var pendingId: String? = null
    private val failed = HashSet<String>()

    fun onFocus(video: Video) {
        pendingId = video.id
        job?.cancel()
        release()
        if (video.id in failed) return
        job = scope.launch {
            delay(DELAY_MS)
            if (pendingId == video.id && allowed()) start(video)
        }
    }

    /** Called by the card losing focus. Ignored if focus has already moved on to a newer card. */
    fun onBlur(videoId: String) {
        if (pendingId != videoId) return
        pendingId = null
        job?.cancel()
        release()
    }

    /** Stops everything and frees the player. Safe to call at any time. */
    fun stop() {
        pendingId = null
        job?.cancel()
        release()
    }

    private fun release() {
        activeId = null
        ready = false
        val old = player
        player = null
        old?.release()
    }

    private fun start(video: Video) {
        val sound = HipoSettings.previewSound.value
        val selector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSizeSd()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !sound)
                    .build(),
            )
        }
        val p = ExoPlayer.Builder(context)
            .setTrackSelector(selector)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(2000, 6000, 500, 1000).build())
            // false: a preview must never pause or duck what the viewer is already listening to.
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .build()
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player === p) ready = true
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (player !== p || videoSize.width <= 0 || videoSize.height <= 0) return
                val turned = videoSize.unappliedRotationDegrees % 180 != 0
                val w = if (turned) videoSize.height.toFloat() else videoSize.width * videoSize.pixelWidthHeightRatio
                val h = if (turned) videoSize.width * videoSize.pixelWidthHeightRatio else videoSize.height.toFloat()
                videoAspect = w / h
            }

            override fun onPlayerError(error: PlaybackException) {
                failed += video.id
                if (player === p) release()
            }
        })
        val startMs = Rules.previewClipStart(video.position, video.duration, CLIP_MS)
        p.setMediaItem(
            MediaItem.Builder()
                .setUri(Uri.parse(video.uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs)
                        .setEndPositionMs(startMs + CLIP_MS)
                        .build(),
                )
                .build(),
        )
        p.repeatMode = Player.REPEAT_MODE_ALL
        p.volume = if (sound) 0.5f else 0f
        p.playWhenReady = true
        player = p
        activeId = video.id
        p.prepare()
    }

    companion object {
        /** Focus must rest this long before a preview loads. */
        const val DELAY_MS = 700L

        /** Length of the looping clip. */
        const val CLIP_MS = 12_000L
    }
}

/**
 * The picture of a running [HoverPreview]. It uses a TextureView, which, unlike the default video
 * surface, follows the card's scaling and rounded corners. Fades in when the first frame is ready.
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
            onDispose {
                // The player may already be released, in which case this is a harmless no-op.
                runCatching { player.clearVideoTextureView(texture) }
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
