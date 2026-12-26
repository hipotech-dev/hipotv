package com.hipotv.player

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog

/**
 * The text of the diagnostics report. It holds what is needed to understand a playback or scan problem and nothing
 * that identifies the owner's files: playback lines go through [LogRedactor], and there are no file names, folders
 * or addresses anywhere else in it. Free of Android types so it can be unit tested.
 */
object DiagnosticsReport {
    /** Playback lines kept in the report. This matches what the playback log holds, so all of it is included. */
    const val MAX_PLAYBACK_LINES = 300

    data class Input(
        val appVersion: String,
        val appCode: Int,
        val device: String,
        val androidSdk: Int,
        val sessionId: String,
        val decoder: String,
        val videoCount: Int?,
        val scan: ScanStats?,
        val settings: List<Pair<String, String>>,
        /** Raw playback log lines, oldest first. They are redacted here. */
        val playbackLines: List<String>,
    )

    fun build(i: Input): String = buildString {
        appendLine("HipoTV diagnostics")
        appendLine("App: ${i.appVersion} (${i.appCode})")
        appendLine("Device: ${i.device}, Android API ${i.androidSdk}")
        appendLine("Session: ${i.sessionId}")
        appendLine("Video decoder: ${i.decoder.ifEmpty { "none used yet" }}")
        appendLine()
        appendLine("Library: ${i.videoCount?.let { "$it videos" } ?: "not loaded"}")
        val s = i.scan
        if (s == null) {
            appendLine("Last scan: none since the app opened")
        } else {
            appendLine(
                "Last scan: examined ${s.examined}, new ${s.newVideos}, unchanged ${s.unchanged}, modified ${s.modified}, " +
                    "removed ${s.removed}, moved ${s.moved}, playable ${s.valid}, may not play ${s.incompatible}, " +
                    "skipped ${s.invalid}, unreadable ${s.unreadable}, duplicates ${s.duplicates}, " +
                    "failed sources ${s.failedSources}, took ${s.elapsedMs} ms",
            )
        }
        appendLine()
        appendLine("Settings")
        for ((name, value) in i.settings) appendLine("  $name: $value")
        appendLine()
        val lines = i.playbackLines.takeLast(MAX_PLAYBACK_LINES)
        appendLine("Playback log (newest last, ${lines.size} lines)")
        if (lines.isEmpty()) appendLine("  nothing recorded yet")
        for (line in lines) appendLine("  " + LogRedactor.redact(line))
    }
}

/** Collects the live values for [DiagnosticsReport]. Android types live here, not in the report. */
internal fun diagnosticsReport(model: MainViewModel): String {
    val s = HipoSettings
    return DiagnosticsReport.build(
        DiagnosticsReport.Input(
            appVersion = BuildConfig.VERSION_NAME,
            appCode = BuildConfig.VERSION_CODE,
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            androidSdk = Build.VERSION.SDK_INT,
            sessionId = PlaybackLog.sessionId,
            decoder = HipoPlaybackService.lastDecoder,
            videoCount = model.videos.value?.size,
            scan = model.lastScan.value,
            settings = listOf(
                "Start mode" to s.defaultStartMode.name,
                "Preview autoplay" to s.previewAutoplay.value.toString(),
                "Preview length" to "${s.previewLengthMs / 1000} s",
                "Watched after" to "${(s.watchedFraction * 100).toInt()} %",
                "Scan on open" to s.autoScan.value.toString(),
                "Debug logging" to s.debugLogging.value.toString(),
            ),
            playbackLines = PlaybackLog.recent().let { entries ->
                // Seconds since the first line shown, so the length of a stall or a wait can be read off.
                val start = entries.firstOrNull()?.atMs ?: 0L
                entries.map { e ->
                    val at = String.format(java.util.Locale.US, "+%.1fs", (e.atMs - start) / 1000.0)
                    "$at ${e.kind.name.take(3).lowercase()} ${e.source} ${e.what}${if (e.detail.isEmpty()) "" else " " + e.detail}"
                }
            },
        ),
    )
}

/**
 * Shows the report on screen, so a problem on a TV with no computer can still be photographed, and offers to share
 * it as text. Sharing needs an app that accepts text; when there is none the dialog says so.
 */
@Composable
internal fun DiagnosticsDialog(report: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val close = remember { FocusRequester() }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { runCatching { close.requestFocus() } }
    val shown = remember(report) { report.lines().take(34) }
    Dialog(onDismissRequest = onClose) {
        Column(
            Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(16.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("Diagnostics", color = Accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text("No file names or folders are included.", color = Muted, fontSize = 12.sp)
            // The text takes only the height left over, so the buttons stay on screen on a TV.
            Column(Modifier.weight(1f, fill = false).clipToBounds()) {
                for (line in shown) {
                    Text(line, color = Color.White, fontSize = 10.sp, maxLines = 2, fontFamily = FontFamily.Monospace)
                }
            }
            if (note.isNotEmpty()) Text(note, color = Accent, fontSize = 12.sp)
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ActionButton(Icons.Filled.Close, "Close", Modifier.focusRequester(close).width(140.dp), onClick = onClose)
                ActionButton(Icons.Filled.Save, "Save file", Modifier.width(160.dp)) {
                    val saved = saveReport(context, report)
                    note = if (saved != null) "Saved: $saved" else "Could not save. Check the drive and the file access permission."
                }
                ActionButton(Icons.Filled.Share, "Share", Modifier.width(140.dp), primary = true) {
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "HipoTV diagnostics")
                        .putExtra(Intent.EXTRA_TEXT, report)
                    note = try {
                        context.startActivity(Intent.createChooser(send, "Share diagnostics"))
                        ""
                    } catch (e: Exception) {
                        "No app on this device can receive the report. Photograph this screen instead."
                    }
                }
            }
        }
    }
}

/** Writes the report to the top folder of a USB drive, or to Downloads. Returns the path, or null when both fail. */
private fun saveReport(context: android.content.Context, report: String): String? {
    // Every volume has an app folder under <root>/Android/data; the first entry is the TV's own storage.
    val usbRoots = context.getExternalFilesDirs(null).drop(1).filterNotNull()
        .map { java.io.File(it.absolutePath.substringBefore("/Android/")) }
    val downloads = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
    val name = "hipotv-log-${System.currentTimeMillis()}.txt"
    for (folder in usbRoots + downloads) {
        val file = java.io.File(folder, name)
        // Downloads may not exist yet on a TV.
        if (runCatching { folder.mkdirs(); file.writeText(report) }.isSuccess) return file.absolutePath
    }
    return null
}
