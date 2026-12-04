@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player

enum class PlayerPanel(val title: String) {
    NONE(""), SETTINGS("Settings"), SPEED("Playback speed"), ASPECT("Aspect ratio"),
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

@Composable
fun ControlBar(
    ui: PlayerUi,
    title: String,
    seekSeconds: Int,
    aspect: String,
    onBack: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Int) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onRepeat: () -> Unit,
    onShuffle: () -> Unit,
    onPanel: (PlayerPanel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playButton = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { playButton.requestFocus() }
    }
    var timelineFocused by remember { mutableStateOf(false) }
    val fraction = if (ui.duration > 0) (ui.position.toFloat() / ui.duration).coerceIn(0f, 1f) else 0f

    Column(modifier.fillMaxWidth().background(Color(0xD9121317)).padding(24.dp)) {
        Text(title, fontSize = 22.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            Text(if (ui.position < 1000) "0:00" else Rules.formatDuration(ui.position), color = Color.White)
            Box(
                Modifier.weight(1f).padding(horizontal = 12.dp)
                    .onFocusChanged { timelineFocused = it.isFocused }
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
                    .border(2.dp, if (timelineFocused) Accent else Color.Transparent)
                    .padding(8.dp),
            ) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            }
            Text(Rules.formatDuration(ui.duration), color = Color.White)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Chip("Previous") { onPrevious() } }
            item { Chip("-${seekSeconds}s") { onSeek(-1) } }
            item {
                Chip(if (ui.playing) "Pause" else "Play", Modifier.focusRequester(playButton)) { onPlayPause() }
            }
            item { Chip("+${seekSeconds}s") { onSeek(1) } }
            item { Chip("Next", active = ui.hasNext) { onNext() } }
            item { Chip(repeatLabel(ui.repeat), active = ui.repeat != Player.REPEAT_MODE_OFF) { onRepeat() } }
            item { Chip(if (ui.shuffle) "Shuffle: On" else "Shuffle: Off", active = ui.shuffle) { onShuffle() } }
        }
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Chip("Back") { onBack() } }
            item { Chip("Subtitles") { onPanel(PlayerPanel.SUBTITLES) } }
            item { Chip("Audio") { onPanel(PlayerPanel.AUDIO) } }
            item { Chip("Speed: ${ui.speed}x") { onPanel(PlayerPanel.SPEED) } }
            item { Chip("Aspect: $aspect") { onPanel(PlayerPanel.ASPECT) } }
            item { Chip("Playlist") { onPanel(PlayerPanel.PLAYLIST) } }
            item { Chip("Info") { onPanel(PlayerPanel.INFO) } }
            item { Chip("Settings") { onPanel(PlayerPanel.SETTINGS) } }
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
    Column(modifier.width(380.dp).fillMaxHeight().background(Color(0xF2121317)).padding(20.dp)) {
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
    Column(modifier.width(380.dp).fillMaxHeight().background(Color(0xF2121317)).padding(20.dp)) {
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
