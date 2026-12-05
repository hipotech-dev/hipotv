@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.media3.common.Player

enum class PlayerPanel(val title: String) {
    NONE(""), SETTINGS("More settings"), SPEED("Playback speed"), ASPECT("Aspect ratio"),
    SUBTITLES("Subtitles"), AUDIO("Audio track"), SEEK("Seek interval"),
    PLAYLIST("Playlist"), INFO("Video information"),
}

/** A snapshot of the player, rebuilt from the real player state. */
data class PlayerUi(
    val index: Int = 0,
    val playing: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val hasNext: Boolean = false,
    val speed: Float = 1f,
    val format: String = "",
)

data class Choice(val label: String, val selected: Boolean, val pick: () -> Unit)

fun repeatLabel(mode: Int) = when (mode) {
    Player.REPEAT_MODE_ONE -> "Repeat: One"
    Player.REPEAT_MODE_ALL -> "Repeat: All"
    else -> "Repeat: Off"
}

const val PLAY_CONTROL = "play"

@Composable
fun ControlBar(
    ui: PlayerUi,
    title: String,
    seekSeconds: Int,
    initialControl: String,
    onFocus: (String) -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Int) -> Unit,
    onSeekTo: (Float) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onRepeat: () -> Unit,
    onShuffle: () -> Unit,
    onPanel: (PlayerPanel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val compact = isCompact()
    val restore = remember { FocusRequester() }
    val start = remember { initialControl }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { restore.requestFocus() }
    }
    var focusedLabel by remember { mutableStateOf("") }
    var timelineFocused by remember { mutableStateOf(false) }
    val fraction = if (ui.duration > 0) (ui.position.toFloat() / ui.duration).coerceIn(0f, 1f) else 0f

    @Composable
    fun control(
        key: String,
        icon: ImageVector,
        label: String,
        active: Boolean,
        enabled: Boolean,
        onClick: () -> Unit,
    ) {
        IconControl(
            icon = icon,
            label = label,
            modifier = if (key == start) Modifier.focusRequester(restore) else Modifier,
            active = active,
            enabled = enabled,
            primary = key == PLAY_CONTROL,
            onFocus = {
                focusedLabel = key
                onFocus(key)
            },
            onClick = onClick,
        )
    }

    // The label follows the current state, so it is looked up by the focused control's key.
    val labels = mapOf(
        "previous" to "Previous video",
        "rewind" to "Back $seekSeconds seconds",
        PLAY_CONTROL to if (ui.playing) "Pause" else "Play",
        "forward" to "Forward $seekSeconds seconds",
        "next" to if (ui.hasNext) "Next video" else "No next video",
        "repeat" to repeatLabel(ui.repeat),
        "shuffle" to if (ui.shuffle) "Shuffle: On" else "Shuffle: Off",
        "subtitles" to "Subtitles",
        "audio" to "Audio track",
        "queue" to "Playlist",
        "more" to "More settings",
    )

    Column(
        modifier.fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000), Color.Black)))
            .padding(horizontal = if (compact) 8.dp else 48.dp)
            .padding(top = 40.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            title,
            fontSize = 20.sp,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (ui.position < 1000) "0:00" else Rules.formatDuration(ui.position),
                color = Muted,
                fontSize = 14.sp,
            )
            Box(
                Modifier.weight(1f).padding(horizontal = 12.dp)
                    .onFocusChanged {
                        timelineFocused = it.isFocused
                        if (it.isFocused) focusedLabel = ""
                    }
                    .onKeyEvent {
                        val direction = when (it.key) {
                            Key.DirectionLeft -> -1
                            Key.DirectionRight -> 1
                            else -> 0
                        }
                        if (direction != 0 && it.type == KeyEventType.KeyDown) onSeek(direction)
                        direction != 0
                    }
                    .focusable()
                    // Touch screens jump to the tapped point.
                    .pointerInput(Unit) {
                        detectTapGestures { onSeekTo((it.x / size.width).coerceIn(0f, 1f)) }
                    }
                    .border(2.dp, if (timelineFocused) Accent else Color.Transparent, RoundedCornerShape(12.dp))
                    .padding(8.dp),
            ) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            }
            Text(Rules.formatDuration(ui.duration), color = Muted, fontSize = 14.sp)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            control("previous", Icons.Filled.SkipPrevious, "Previous video", false, true, onPrevious)
            control(
                "rewind",
                if (seekSeconds == 10) Icons.Filled.Replay10 else Icons.Filled.FastRewind,
                "Rewind",
                false,
                true,
                { onSeek(-1) },
            )
            control(
                PLAY_CONTROL,
                if (ui.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                "Play or pause",
                false,
                true,
                onPlayPause,
            )
            control(
                "forward",
                if (seekSeconds == 10) Icons.Filled.Forward10 else Icons.Filled.FastForward,
                "Forward",
                false,
                true,
                { onSeek(1) },
            )
            control("next", Icons.Filled.SkipNext, "Next video", false, ui.hasNext, onNext)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 16.dp),
            modifier = Modifier.padding(top = 4.dp),
        ) {
            control(
                "repeat",
                if (ui.repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                "Repeat",
                ui.repeat != Player.REPEAT_MODE_OFF,
                true,
                onRepeat,
            )
            control("shuffle", Icons.Filled.Shuffle, "Shuffle", ui.shuffle, true, onShuffle)
            control("subtitles", Icons.Filled.Subtitles, "Subtitles", false, true) { onPanel(PlayerPanel.SUBTITLES) }
            control("audio", Icons.Filled.Audiotrack, "Audio track", false, true) { onPanel(PlayerPanel.AUDIO) }
            control("queue", Icons.AutoMirrored.Filled.QueueMusic, "Playlist", false, true) { onPanel(PlayerPanel.PLAYLIST) }
            control("more", Icons.Filled.MoreHoriz, "More settings", false, true) { onPanel(PlayerPanel.SETTINGS) }
        }
        Text(labels[focusedLabel] ?: "", color = Muted, fontSize = 13.sp)
    }
}

@Composable
fun ResumeDialog(
    name: String,
    position: Long,
    onResume: () -> Unit,
    onRestart: () -> Unit,
    onCancel: () -> Unit,
) {
    val resume = remember { FocusRequester() }
    Dialog(onDismissRequest = onCancel) {
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { resume.requestFocus() }
        }
        Column(
            Modifier.clip(RoundedCornerShape(16.dp)).background(Panel).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(name, color = Color.White, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Chip("Resume at ${Rules.formatDuration(position)}", Modifier.focusRequester(resume), onClick = onResume)
            Chip("Play from beginning", onClick = onRestart)
        }
    }
}

/** Side panel used for the settings menu and every list of choices. */
@Composable
fun ChoicePanel(title: String, choices: List<Choice>, modifier: Modifier = Modifier) {
    val first = remember(title) { FocusRequester() }
    val start = remember(title) { choices.indexOfFirst { it.selected }.coerceAtLeast(0) }
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(title) {
        if (choices.isNotEmpty()) {
            state.scrollToItem(start)
            withFrameNanos { }
            runCatching { first.requestFocus() }
        }
    }
    Column(modifier.widthIn(max = 380.dp).fillMaxWidth().fillMaxHeight().background(Color(0xF2101827)).padding(20.dp)) {
        Text(title, fontSize = 22.sp, color = Accent, modifier = Modifier.padding(bottom = 12.dp))
        if (choices.isEmpty()) Text("No options for this video. Press Back.", color = Color.White)
        LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(choices) { i, choice ->
                val base = if (i == start) Modifier.focusRequester(first) else Modifier
                Chip(
                    (if (choice.selected) "● " else "") + choice.label,
                    base.fillMaxWidth(),
                    active = choice.selected,
                ) { choice.pick() }
            }
        }
    }
}

@Composable
fun InfoPanel(video: Video, ui: PlayerUi, modifier: Modifier = Modifier, onClose: () -> Unit) {
    val close = remember { FocusRequester() }
    LaunchedEffect(Unit) { close.requestFocus() }
    val size = Formatter.formatFileSize(LocalContext.current, video.size)
    Column(modifier.widthIn(max = 380.dp).fillMaxWidth().fillMaxHeight().background(Color(0xF2101827)).padding(20.dp)) {
        Text("Video information", fontSize = 22.sp, color = Accent)
        Text(
            "${video.name}\n\nFolder: ${video.folder.ifEmpty { "/" }}\nStorage: ${video.volume}\n" +
                "Size: $size\nDuration: ${Rules.formatDuration(ui.duration)}\n${ui.format}",
            color = Color.White,
            modifier = Modifier.padding(vertical = 16.dp),
        )
        Chip("Close", Modifier.focusRequester(close)) { onClose() }
    }
}
