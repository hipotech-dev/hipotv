package com.hipotv.player

import java.io.File

/** Everything the update screens can show. Each case has its own wording and look in [UpdateUi]. */
internal sealed interface UpdateState {
    object Idle : UpdateState
    object Checking : UpdateState
    data class UpToDate(val checkedAtMs: Long) : UpdateState
    data class CheckFailed(val error: UpdateError) : UpdateState
    data class Available(val update: AvailableUpdate) : UpdateState
    data class Downloading(val update: AvailableUpdate, val done: Long, val total: Long) : UpdateState
    data class Verifying(val update: AvailableUpdate) : UpdateState
    /** Downloaded and verified. [notice] explains why it is still waiting, for example a cancelled installation. */
    data class Ready(val update: AvailableUpdate, val file: File, val notice: UpdateError? = null) : UpdateState
    data class NeedsAuthorization(val update: AvailableUpdate, val file: File) : UpdateState
    data class Installing(val update: AvailableUpdate, val file: File) : UpdateState
    data class DownloadFailed(val update: AvailableUpdate, val error: UpdateError) : UpdateState
    data class VerificationFailed(val update: AvailableUpdate, val error: UpdateError) : UpdateState
}

internal val UpdateState.update: AvailableUpdate?
    get() = when (this) {
        is UpdateState.Available -> update
        is UpdateState.Downloading -> update
        is UpdateState.Verifying -> update
        is UpdateState.Ready -> update
        is UpdateState.NeedsAuthorization -> update
        is UpdateState.Installing -> update
        is UpdateState.DownloadFailed -> update
        is UpdateState.VerificationFailed -> update
        else -> null
    }

enum class Tone { NEUTRAL, BUSY, GOOD, ATTENTION, BAD }

/** One line for the Settings list: what to say and how to colour it. [progress] is 0..1 while downloading. */
internal data class StatusLine(val title: String, val summary: String, val value: String, val tone: Tone, val progress: Float? = null)

internal object UpdateStatus {
    fun describe(state: UpdateState): StatusLine = when (state) {
        UpdateState.Idle -> StatusLine("Software updates", "Select Check for updates to look for a new version.", "", Tone.NEUTRAL)
        UpdateState.Checking -> StatusLine("Checking for updates", "Looking for a newer HipoTV…", "", Tone.BUSY)
        is UpdateState.UpToDate -> StatusLine("HipoTV is up to date", "You have the latest version.", "", Tone.GOOD)
        is UpdateState.CheckFailed -> StatusLine("Could not check for updates", state.error.userMessage, "", Tone.BAD)
        is UpdateState.Available -> StatusLine(
            "Update available",
            "Version ${state.update.versionName} is ready to download" + sizeNote(state.update) + ". Select to see what is new.",
            state.update.versionName, Tone.ATTENTION,
        )
        is UpdateState.Downloading -> StatusLine(
            "Downloading update",
            progressText(state.done, state.total),
            "${UpdateFormat.percent(state.done, state.total)}%", Tone.BUSY,
            if (state.total > 0) (state.done.toFloat() / state.total).coerceIn(0f, 1f) else 0f,
        )
        is UpdateState.Verifying -> StatusLine("Verifying update", "Checking that the file is complete and genuine…", "", Tone.BUSY)
        is UpdateState.Ready -> StatusLine(
            "Ready to install",
            state.notice?.userMessage ?: "The update is downloaded and verified. Select to install.",
            state.update.versionName, Tone.ATTENTION,
        )
        is UpdateState.NeedsAuthorization -> StatusLine(
            "Permission needed to install",
            "Allow HipoTV to install updates in Android settings, then come back. Select to open the setting.",
            "", Tone.ATTENTION,
        )
        is UpdateState.Installing -> StatusLine(
            "Installation started",
            "Follow Android's prompts to finish. If nothing appeared, select to try again.",
            "", Tone.BUSY,
        )
        is UpdateState.DownloadFailed -> StatusLine("Download failed", state.error.userMessage + " Select to retry.", "", Tone.BAD)
        is UpdateState.VerificationFailed -> StatusLine("Update could not be verified", state.error.userMessage + " Select to download again.", "", Tone.BAD)
    }

    private fun sizeNote(u: AvailableUpdate) = UpdateFormat.size(u.apkSize).let { if (it.isEmpty()) "" else " ($it)" }

    private fun progressText(done: Long, total: Long): String {
        val d = UpdateFormat.size(done).ifEmpty { "0 KB" }
        val t = UpdateFormat.size(total)
        return if (t.isEmpty()) d else "$d of $t"
    }
}
