package com.hipotv.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.focusable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private fun onOff(on: Boolean) = if (on) "On" else "Off"

/** Every setting here is saved at once and read by the screen it affects; nothing is decorative. */
@Composable
internal fun SettingsScreen(
    model: MainViewModel,
    scanning: Boolean,
    onAddFolder: () -> Unit,
    onGrant: () -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val message by model.message.collectAsStateWithLifecycle()
    var background by remember { mutableStateOf(PlaybackSettings.continueInBackground(context)) }
    var confirming by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }
    if (showLog) PlaybackLogDialog { showLog = false }
    var showDiagnostics by remember { mutableStateOf(false) }
    if (showDiagnostics) DiagnosticsDialog(remember { diagnosticsReport(model) }) { showDiagnostics = false }
    val s = HipoSettings
    val updates = remember { (context.applicationContext as HipoApp).updates }
    val updateState by updates.state.collectAsStateWithLifecycle()
    val lastCheck by updates.lastCheckMs.collectAsStateWithLifecycle()
    // Opening Settings refreshes the update status, at most every few minutes and never in the way of anything.
    LaunchedEffect(Unit) { updates.check(CheckTrigger.SETTINGS) }
    if (confirming) {
        ExitDialog(onConfirm = { confirming = false; onExit() }, onCancel = { confirming = false })
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Group("APPEARANCE") }
        item {
            SettingRow("Accent color", "The highlight used for focus and progress", s.accentTitle, accent = true) {
                s.cycle(s.accent, AccentChoice.entries.size)
            }
        }
        item {
            SettingRow("Card size", "Compact fits more on screen; spacious reads from further away", if (s.compactCards.value) "Compact" else "Spacious") {
                s.toggle(s.compactCards)
            }
        }
        item {
            SettingRow("Hero banner", "The large featured video at the top of Home", onOff(s.heroBanner.value), on = s.heroBanner.value) {
                s.toggle(s.heroBanner)
            }
        }
        item {
            SettingRow("Sidebar auto-hide", "Fold the sidebar to icons when you leave it", onOff(s.sidebarAutoHide.value), on = s.sidebarAutoHide.value) {
                s.toggle(s.sidebarAutoHide)
            }
        }
        item {
            SettingRow("Sidebar hide delay", "How long it waits before folding", "${s.delaySteps[s.sidebarDelay.value.coerceIn(0, s.delaySteps.lastIndex)]} s") {
                s.cycle(s.sidebarDelay, s.delaySteps.size)
            }
        }
        item {
            SettingRow("Sidebar animation", "Slide smoothly instead of jumping", onOff(s.sidebarAnimation.value), on = s.sidebarAnimation.value) {
                s.toggle(s.sidebarAnimation)
            }
        }
        item {
            SettingRow("Pin sidebar open", "Keep labels showing and move the page aside", onOff(s.sidebarPinned.value), on = s.sidebarPinned.value) {
                s.toggle(s.sidebarPinned)
            }
        }

        item { Group("PLAYBACK") }
        item {
            SettingRow(
                "When I press Play",
                "For a video you left part-way through",
                s.startModeTitles[s.defaultStart.value.coerceIn(0, s.startModeTitles.lastIndex)],
            ) { s.cycle(s.defaultStart, s.startModes.size) }
        }
        item {
            SettingRow("Preview autoplay", "Play a short clip when you rest on a video", onOff(s.previewAutoplay.value), on = s.previewAutoplay.value) {
                s.toggle(s.previewAutoplay)
            }
        }
        item {
            SettingRow("Preview sound", "Off by default; previews never interrupt what is playing", onOff(s.previewSound.value), on = s.previewSound.value) {
                s.toggle(s.previewSound)
            }
        }
        item {
            SettingRow("Preview delay", "How long to rest on a video before its preview starts", "${s.previewDelayMs} ms") {
                s.cycle(s.previewDelay, s.previewDelaySteps.size)
            }
        }
        item {
            SettingRow("Watched after", "How much of a video must play before it is marked watched", "${(s.watchedFraction * 100).toInt()} %") {
                s.cycle(s.watchedThreshold, s.watchedSteps.size)
            }
        }
        item {
            SettingRow("Preview length", "How long a preview clip plays before it stops", "${s.previewLengthMs / 1000} s") {
                s.cycle(s.previewLength, s.previewLengthSteps.size)
            }
        }
        item {
            SettingRow("Keep playing after leaving the player", "Continue in the mini-player or background", onOff(background), on = background) {
                background = !background
                PlaybackSettings.setContinueInBackground(context, background)
            }
        }

        item { Group("SOUNDS") }
        item {
            SettingRow("Startup sound", "The HipoTV signature when the app opens", onOff(s.startupSound.value), on = s.startupSound.value) {
                s.toggle(s.startupSound)
            }
        }
        item {
            SettingRow("Sound volume", "Select to change and hear a sample", "${s.volumeSteps[s.volumeStep.value.coerceIn(0, s.volumeSteps.lastIndex)]}%") {
                s.cycle(s.volumeStep, s.volumeSteps.size)
                scope.launch {
                    StartupSound.stop()
                    StartupSound.play(context, s.volume)
                }
            }
        }

        item { Group("ANIMATIONS") }
        item {
            SettingRow("Startup animation", "The animated logo when the app opens", onOff(s.startupAnimation.value), on = s.startupAnimation.value) {
                s.toggle(s.startupAnimation)
            }
        }
        item {
            SettingRow("Interface transitions", "Fade between pages", onOff(s.interfaceTransitions.value), on = s.interfaceTransitions.value) {
                s.toggle(s.interfaceTransitions)
            }
        }
        item {
            SettingRow("Reduced motion", "Turns off zoom, glow and slide effects", onOff(s.reducedMotion.value), on = s.reducedMotion.value) {
                s.toggle(s.reducedMotion)
            }
        }

        item { Group("LIBRARY") }
        item {
            SettingRow("Scan when the app opens", "Look for new videos at every launch", onOff(s.autoScan.value), on = s.autoScan.value) {
                s.toggle(s.autoScan)
            }
        }
        item {
            SettingRow(
                if (scanning) "Cancel scan" else "Scan now",
                message.ifEmpty { "Look for videos on internal and connected storage" },
                "",
            ) { if (scanning) model.cancelScan() else model.scan() }
        }
        item { SettingRow("Add folder", "Authorize a location the scan cannot reach on its own", "") { onAddFolder() } }
        if (!model.scanner.hasPermission()) {
            item { SettingRow("Grant storage access", "Needed to find videos on this device", "") { onGrant() } }
        }

        if (updates.enabled) {
            item { Group("UPDATES") }
            item { SettingRow("Installed version", "HipoTV on this device", "${updates.installedName} (${updates.installedCode})") {} }
            item {
                val latest = updateState.update?.versionName
                    ?: if (updateState is UpdateState.UpToDate) updates.installedName else "Not checked"
                SettingRow("Latest version", "The newest stable release on GitHub", latest, on = updateState.update != null) {}
            }
            item {
                val line = UpdateStatus.describe(updateState)
                SettingRow(line.title, line.summary, line.value, on = line.tone == Tone.ATTENTION || line.tone == Tone.GOOD) {
                    when (updateState) {
                        is UpdateState.Idle, is UpdateState.UpToDate, is UpdateState.CheckFailed -> updates.check(CheckTrigger.MANUAL)
                        is UpdateState.Checking -> Unit
                        else -> updates.openPrompt()
                    }
                }
            }
            val progress = UpdateStatus.describe(updateState).progress
            if (progress != null) {
                item { UpdateProgressBar(progress, Modifier.padding(horizontal = 18.dp)) }
            }
            item {
                SettingRow("Check for updates", "Last checked: ${UpdateFormat.checked(System.currentTimeMillis(), lastCheck)}", "") {
                    updates.check(CheckTrigger.MANUAL)
                }
            }
            item {
                SettingRow("Check when HipoTV opens", "Look for a new version a few seconds after launch", onOff(s.updateAutoCheck.value), on = s.updateAutoCheck.value) {
                    s.toggle(s.updateAutoCheck)
                }
            }
            item {
                val days = UpdateRules.remindDays[s.updateRemind.value.coerceIn(0, UpdateRules.remindDays.lastIndex)]
                SettingRow("Remind me again after", "How long Remind Me Later stays quiet", if (days == 1) "1 day" else "$days days") {
                    s.cycle(s.updateRemind, UpdateRules.remindDays.size)
                }
            }
        }

        item { Group("DIAGNOSTICS") }
        item {
            SettingRow("Playback log", "The last playback events. Photograph it if playback misbehaves", "") { showLog = true }
        }
        item {
            SettingRow("Diagnostics report", "Version, last scan and recent playback events, with no file names. Can be shared", "") { showDiagnostics = true }
        }

        item { Group("APPLICATION") }
        item {
            SettingRow("Confirm before exit", "Ask before Exit HipoTV closes the app", onOff(s.confirmExit.value), on = s.confirmExit.value) {
                s.toggle(s.confirmExit)
            }
        }
        item {
            SettingRow(
                "Direct video output",
                "Draws full-screen video on the TV's own video layer. Turn off if a video shows a blue or black screen. Applies the next time a video opens",
                onOff(s.directVideo.value),
                on = s.directVideo.value,
            ) { s.toggle(s.directVideo) }
        }
        item {
            SettingRow("Debug logging", "Adds file names and paths to the system log. Leave off unless troubleshooting", onOff(s.debugLogging.value), on = s.debugLogging.value) {
                s.toggle(s.debugLogging)
            }
        }
        item {
            SettingRow(
                "Exit HipoTV",
                "Stops playback, removes the notification and closes the app. The Home button does not do this",
                "",
            ) { if (s.confirmExit.value) confirming = true else onExit() }
        }
    }
}

/**
 * The recent playback events, newest first, so a problem on a TV without a computer can still be reported.
 * A remote cannot scroll a dialog, so the log is shown a page at a time: Down shows older lines, Up newer ones.
 */
@Composable
private fun PlaybackLogDialog(onClose: () -> Unit) {
    val lines = remember {
        PlaybackLog.recent().asReversed().map { e ->
            "${e.kind.name.take(3).lowercase()} ${e.source} ${e.what}${if (e.detail.isEmpty()) "" else " " + e.detail}"
        }
    }
    val pageSize = 12
    val pages = ((lines.size + pageSize - 1) / pageSize).coerceAtLeast(1)
    var page by remember { mutableStateOf(0) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(Panel, RoundedCornerShape(16.dp))
                .padding(20.dp)
                .focusRequester(focus)
                .focusable()
                .onKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when (e.key) {
                        Key.DirectionDown, Key.PageDown, Key.DirectionRight -> { page = (page + 1).coerceAtMost(pages - 1); true }
                        Key.DirectionUp, Key.PageUp, Key.DirectionLeft -> { page = (page - 1).coerceAtLeast(0); true }
                        else -> false
                    }
                },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Playback log  (session ${PlaybackLog.sessionId}, newest first)  page ${page + 1}/$pages", color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (lines.isEmpty()) Text("Nothing recorded yet.", color = Muted, fontSize = 13.sp)
            for (line in lines.drop(page * pageSize).take(pageSize)) {
                Text(line, color = Color.White, fontSize = 11.sp, maxLines = 2, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (pages > 1) Text("Down: older lines    Up: newer lines    Back: close", color = Muted, fontSize = 11.sp)
        }
    }
}

/** Asks before the one action that ends playback and closes the app. Focus starts on Cancel so a stray OK is safe. */
@Composable
private fun ExitDialog(onConfirm: () -> Unit, onCancel: () -> Unit) {
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
    Dialog(onDismissRequest = onCancel) {
        Column(
            Modifier.background(Panel, RoundedCornerShape(16.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Exit HipoTV?", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Playback will stop and the app will close.", color = Muted, fontSize = 15.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(Icons.Filled.Close, "Cancel", Modifier.focusRequester(cancel).width(140.dp), onClick = onCancel)
                ActionButton(Icons.Filled.PowerSettingsNew, "Exit", Modifier.width(140.dp), primary = true, onClick = onConfirm)
            }
        }
    }
}

@Composable
private fun Group(title: String) {
    Text(
        title,
        color = Accent,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 2.sp,
        modifier = Modifier.padding(top = 14.dp, bottom = 2.dp, start = 4.dp),
    )
}

@Composable
private fun SettingRow(
    title: String,
    summary: String,
    value: String,
    on: Boolean = false,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().tvClickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(summary, color = Faint, fontSize = 13.sp, maxLines = 1)
        }
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(16.dp))
            Text(
                value,
                color = if (on || accent) Accent else Muted,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

/** What HipoTV is, and what the library holds. Kept short on purpose. */
@Composable
internal fun AboutScreen(all: List<Video>) {
    Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Image(
            painterResource(R.drawable.logo),
            contentDescription = "HipoTV",
            contentScale = ContentScale.FillWidth,
            modifier = Modifier.width(300.dp),
        )
        Text("Your TV. Your Videos. Your Entertainment.", color = Muted, fontSize = 18.sp)
        Text("Version ${BuildConfig.VERSION_NAME}", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(4.dp))
        Column(
            Modifier.fillMaxWidth().tvStatic(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("In your library", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
            Text(
                "${all.size} videos  •  ${Library.internal(all).size} on internal storage  •  ${Library.external(all).size} on external storage",
                color = Color.White,
                fontSize = 16.sp,
            )
            Text(
                "${Library.favorites(all).size} favorites  •  ${Library.history(all).size} played",
                color = Muted,
                fontSize = 14.sp,
            )
        }
    }
}

/** A quiet panel for information that is not clickable. */
private fun Modifier.tvStatic(): Modifier =
    this.background(Secondary, RoundedCornerShape(14.dp)).padding(18.dp)
