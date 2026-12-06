package com.hipotv.player

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private val BadColor = Color(0xFFFF8A80)

/** A thin progress bar in the accent colour. [fraction] is 0..1. */
@Composable
internal fun UpdateProgressBar(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Focused)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(Accent))
    }
}

/**
 * The update announcement. It follows the live [UpdateManager.state], so the same card shows the offer, the
 * download, the verification and any problem. Every action is a focusable button: Left/Right moves between
 * them and OK presses one. Back closes the card and counts as "Remind me later".
 */
@Composable
internal fun UpdateDialog(updates: UpdateManager, shown: AvailableUpdate) {
    val state by updates.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var notesOpen by remember { mutableStateOf(false) }
    val primary = remember { FocusRequester() }
    // Put focus on the main action whenever the card changes what it is offering.
    LaunchedEffect(state::class) { runCatching { primary.requestFocus() } }

    Dialog(
        onDismissRequest = { updates.postpone() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier.fillMaxWidth(0.92f).widthIn(max = 720.dp)
                .background(Panel, RoundedCornerShape(20.dp)).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Image(
                    painterResource(R.drawable.logo),
                    contentDescription = "HipoTV",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.width(120.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("A New HipoTV Experience Is Ready!", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "Version ${shown.versionName} is now available. Enjoy the latest improvements, performance enhancements and new features.",
                        color = Muted,
                        fontSize = 14.sp,
                    )
                }
            }

            VersionStrip(updates.installedName, shown)

            val notes = remember(shown.notes) { ReleaseNotes.parse(shown.notes) }
            if (notesOpen) NotesPanel(notes) else if (notes.isNotEmpty()) NotesPreview(notes)

            StatusBlock(state)

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                val first = Modifier.weight(1f).focusRequester(primary)
                val rest = Modifier.weight(1f)
                when (val s = state) {
                    is UpdateState.Available, is UpdateState.DownloadFailed, is UpdateState.VerificationFailed -> {
                        val retry = s !is UpdateState.Available
                        ActionButton(if (retry) Icons.Filled.Refresh else Icons.Filled.Download, if (retry) "Try Again" else "Update Now", first, primary = true) { updates.startUpdate() }
                        ActionButton(Icons.Filled.Schedule, "Remind Me Later", rest) { updates.postpone() }
                        if (notes.isNotEmpty()) {
                            ActionButton(Icons.Filled.Info, if (notesOpen) "Hide Notes" else "What's New", rest, active = notesOpen) { notesOpen = !notesOpen }
                        }
                    }
                    is UpdateState.Downloading -> {
                        ActionButton(Icons.Filled.Close, "Hide", first) { updates.postpone() }
                        ActionButton(Icons.Filled.Close, "Cancel Download", rest) { updates.cancelDownload() }
                    }
                    is UpdateState.Verifying, is UpdateState.Checking -> {
                        ActionButton(Icons.Filled.Close, "Hide", first) { updates.postpone() }
                    }
                    is UpdateState.Ready -> {
                        ActionButton(Icons.Filled.SystemUpdate, "Install Now", first, primary = true) { updates.install() }
                        ActionButton(Icons.Filled.Schedule, "Remind Me Later", rest) { updates.postpone() }
                    }
                    is UpdateState.NeedsAuthorization -> {
                        ActionButton(Icons.Filled.Settings, "Open Settings", first, primary = true) {
                            if (!updates.openInstallSettings(context)) {
                                Toast.makeText(
                                    context,
                                    "This device has no screen for this. Open Android Settings, Apps, Special access, Install unknown apps, then HipoTV.",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                        ActionButton(Icons.Filled.Schedule, "Later", rest) { updates.postpone() }
                    }
                    is UpdateState.Installing -> {
                        ActionButton(Icons.Filled.SystemUpdate, "Install Again", first, primary = true) { updates.install() }
                        ActionButton(Icons.Filled.Close, "Close", rest) { updates.postpone() }
                    }
                    else -> {
                        ActionButton(Icons.Filled.Close, "Close", first) { updates.postpone() }
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionStrip(installed: String, update: AvailableUpdate) {
    Row(
        Modifier.fillMaxWidth().background(Secondary, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text("INSTALLED", color = Faint, fontSize = 11.sp, letterSpacing = 2.sp)
            Text(installed, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
        Text("→", color = Faint, fontSize = 20.sp)
        Column {
            Text("NEW", color = Accent, fontSize = 11.sp, letterSpacing = 2.sp)
            Text(update.versionName, color = Accent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            val date = UpdateFormat.date(update.publishedAt)
            val size = UpdateFormat.size(update.apkSize)
            if (date != null) Text("Released $date", color = Muted, fontSize = 13.sp)
            if (size.isNotEmpty()) Text(size, color = Muted, fontSize = 13.sp)
        }
    }
}

/** The first few lines of the release notes, so the card says what changed without any extra step. */
@Composable
private fun NotesPreview(sections: List<NoteSection>) {
    val lines = sections.flatMap { it.items }.take(3)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (item in lines) Text("•  $item", color = Color.White, fontSize = 14.sp, maxLines = 2)
    }
}

/** The full What's New. A remote can scroll it with Up and Down while it has focus. */
@Composable
private fun NotesPanel(sections: List<NoteSection>) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxWidth().heightIn(max = 220.dp)
            .background(Secondary, RoundedCornerShape(12.dp))
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    e.key == Key.DirectionDown && scroll.canScrollForward -> { scope.launch { scroll.animateScrollBy(140f) }; true }
                    e.key == Key.DirectionUp && scroll.canScrollBackward -> { scope.launch { scroll.animateScrollBy(-140f) }; true }
                    else -> false
                }
            }
            .focusable()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (sections.isEmpty()) Text("Improvements and fixes.", color = Muted, fontSize = 14.sp)
        for (section in sections) {
            Text(section.title.uppercase(), color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
            for (item in section.items) Text("•  $item", color = Color.White, fontSize = 14.sp)
        }
    }
}

/** Progress, or the reason something stopped, in words an ordinary user can act on. */
@Composable
private fun StatusBlock(state: UpdateState) {
    val line = UpdateStatus.describe(state)
    when (state) {
        is UpdateState.Available -> Unit
        is UpdateState.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            UpdateProgressBar(line.progress ?: 0f)
            Row {
                Text(line.summary, color = Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(line.value, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        else -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(line.title, color = if (line.tone == Tone.BAD) BadColor else Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(line.summary, color = Muted, fontSize = 13.sp)
        }
    }
}

/** Hosts the dialog when the manager asks for it. Placed once, high in the screen tree. */
@Composable
internal fun UpdatePromptHost(updates: UpdateManager) {
    val update by updates.prompt.collectAsStateWithLifecycle()
    update?.let { UpdateDialog(updates, it) }
}
