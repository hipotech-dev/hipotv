@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.view.LayoutInflater
import androidx.compose.runtime.key
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/**
 * Compact player docked at the bottom of the main screens. It controls the same session as the
 * full-screen player and shows a live preview while it is in front. Every control takes D-pad focus.
 */
@Composable
fun MiniPlayer(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val manager = remember { (context.applicationContext as HipoApp).playback }
    val state by manager.state.collectAsStateWithLifecycle()
    if (!state.miniPlayerVisible(fullScreenShown = false)) return
    // A phone has room for fewer buttons; tapping the picture or title still expands.
    val compact = isCompact()

    // Keeps the position bar moving; the session itself only reports changes. It stops while the
    // app is in the background, so nothing polls for a screen nobody sees.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                manager.refresh()
                // A paused or finished session reports every change as an event; only a moving one needs the clock.
                val moving = manager.state.value.let { it.playing || it.buffering }
                delay(if (moving) 500 else 2000)
            }
        }
    }

    Row(
        modifier.fillMaxWidth().height(84.dp).background(Panel).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        var focused by remember { mutableStateOf(false) }
        // Preview and title together are one focus target that expands the player.
        Row(
            Modifier.weight(1f).fillMaxHeight()
                .onFocusChanged { focused = it.isFocused }
                .border(BorderStroke(3.dp, if (focused) Accent else Color.Transparent), RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(if (focused) Focused else Color.Transparent)
                .clickable { PlayerActivity.expand(context) }
                .padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiniVideo(manager, Modifier.width(if (compact) 80.dp else 112.dp).fillMaxHeight().clip(RoundedCornerShape(6.dp)))
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    state.title,
                    color = Color.White,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        state.error != null -> "Cannot play this video. Press play to retry"
                        state.audioOnlyFallback -> "Sound only: this device cannot show the picture"
                        state.noPictureTrack -> "Sound only: no picture found in this file"
                        state.pictureMissing -> "Picture not showing. Press play to restart"
                        state.recoveringPicture -> "Restoring the picture..."
                        state.loadingStalled -> "Not loading. Press play to retry"
                        state.connection != Connection.CONNECTED -> "Reconnecting..."
                        state.loading -> "Loading..."
                        state.playing -> "Playing"
                        state.ended -> "Finished"
                        else -> "Paused"
                    },
                    color = Muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(3.dp).background(NavBackground)) {
                    Box(Modifier.fillMaxWidth(state.progress).fillMaxHeight().background(Accent))
                }
            }
        }
        if (!compact) {
            IconControl(Icons.Filled.SkipPrevious, "Previous video", enabled = true) { manager.previous() }
        }
        IconControl(
            if (state.showsPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            if (state.showsPlaying) "Pause" else "Play",
            active = true,
        ) { manager.togglePlayPause() }
        IconControl(Icons.Filled.SkipNext, "Next video", enabled = state.hasNext) { manager.next() }
        if (!compact) {
            IconControl(Icons.Filled.OpenInFull, "Open full screen") { PlayerActivity.expand(context) }
        }
        IconControl(Icons.Filled.Close, "Stop and close") { manager.stop() }
    }
}

/**
 * Live preview from the shared player. It takes the video surface only while its screen is in front: a screen
 * that the full-screen player is opening over is still "started", and must not take the picture from it.
 */
@Composable
private fun MiniVideo(manager: PlaybackManager, modifier: Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The same video output as the full-screen player, so the "Direct video output" setting applies to both.
    // With different surface types, one screen can show the picture while the other stays black.
    val direct = HipoSettings.directVideo.value
    val view = remember(direct) {
        val layout = if (direct) R.layout.hipo_player_surface else R.layout.hipo_player_texture
        (LayoutInflater.from(context).inflate(layout, null) as PlayerView).apply {
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }
    DisposableEffect(lifecycle, view) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) manager.attach(view, freshDecoder = true)
            else if (event == Lifecycle.Event.ON_STOP) manager.detach(view)
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) manager.attach(view, freshDecoder = true)
        onDispose {
            lifecycle.removeObserver(observer)
            manager.detach(view)
        }
    }
    // AndroidView runs its factory once; the key swaps in the new view when the setting changes.
    key(view) { AndroidView(factory = { view }, modifier = modifier.clipToBounds().background(Color.Black)) }
}
