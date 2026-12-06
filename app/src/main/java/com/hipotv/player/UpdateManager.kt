package com.hipotv.player

import android.app.Activity
import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Why a check runs. Launch checks are automatic and throttled; a manual check always runs. */
internal enum class CheckTrigger(val gapMs: Long) {
    LAUNCH(UpdateRules.LAUNCH_CHECK_GAP_MS),
    SETTINGS(UpdateRules.SETTINGS_CHECK_GAP_MS),
    MANUAL(0L),
}

/**
 * The one owner of update state, shared by the whole app. It outlives activities (it runs on the app scope),
 * never touches the playback service or audio focus, and never lets a failure reach the rest of the app.
 */
internal class UpdateManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val isPlaying: () -> Boolean,
) {
    private val prefs = context.getSharedPreferences("hipotv_update", Context.MODE_PRIVATE)
    private val repo = BuildConfig.UPDATE_REPO
    private val repository = UpdateRepository(context, repo, BuildConfig.APPLICATION_ID)
    private val downloader = UpdateDownloader(context)

    /** False when the build carries no usable repository, so the updater stays off instead of guessing. */
    val enabled = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$").matches(repo)

    val installedCode: Long = BuildConfig.VERSION_CODE.toLong()
    val installedName: String = BuildConfig.VERSION_NAME

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** The update the dialog is showing, or null when no dialog should be open. */
    private val _prompt = MutableStateFlow<AvailableUpdate?>(null)
    val prompt: StateFlow<AvailableUpdate?> = _prompt.asStateFlow()

    private val _lastCheckMs = MutableStateFlow(prefs.getLong("last_success", 0L))
    val lastCheckMs: StateFlow<Long> = _lastCheckMs.asStateFlow()

    private val requests = Channel<InstallRequest>(Channel.CONFLATED)
    /** Collected by the visible activity, which is the only thing that can launch the system installer. */
    val installRequests: Flow<InstallRequest> = requests.receiveAsFlow()

    /** True while HipoTV's main screen is in front. Nothing is launched over the full-screen player. */
    @Volatile var foreground = false

    private var job: Job? = null

    /** The version just installed by an update, or null. Read once at launch to say "Updated to ...". */
    val justUpdatedTo: String? = run {
        val seen = prefs.getLong("seen_code", 0L)
        prefs.edit().putLong("seen_code", installedCode).apply()
        if (seen in 1 until installedCode) installedName else null
    }

    init {
        scope.launch {
            // Whatever an earlier version left behind (finished installs, abandoned downloads) goes now.
            runCatching { downloader.cleanup(installedCode, null) }
        }
    }

    private fun busy() = when (_state.value) {
        is UpdateState.Checking, is UpdateState.Downloading, is UpdateState.Verifying, is UpdateState.Installing -> true
        else -> false
    }

    // ---- Checking ----

    /**
     * The explicit Exit ends the session for good, so the next launch must behave like a first launch: the check
     * is not skipped for having run recently, and an offer that was put off with "remind me later" is shown again.
     * Written synchronously, because the process is ended right after.
     */
    fun resetForExit() {
        prefs.edit().remove("last_attempt").remove("snoozed_code").remove("snooze_until").commit()
    }

    /** Called once per app launch. Waits a few seconds so the screen and the library scan start first. */
    fun onLaunch() {
        if (!enabled || !HipoSettings.updateAutoCheck.value) return
        scope.launch {
            delay(LAUNCH_DELAY_MS)
            runCheck(CheckTrigger.LAUNCH)
        }
    }

    fun check(trigger: CheckTrigger) {
        if (!enabled) return
        scope.launch { runCheck(trigger) }
    }

    private suspend fun runCheck(trigger: CheckTrigger) {
        if (busy()) return
        val now = System.currentTimeMillis()
        if (!UpdateRules.shouldCheck(now, prefs.getLong("last_attempt", 0L), trigger.gapMs, repository.blockedUntilMs())) return
        val before = _state.value
        _state.value = UpdateState.Checking
        prefs.edit().putLong("last_attempt", now).apply()
        when (val result = repository.fetch()) {
            is Fetch.Found -> onFound(result.update, trigger, before)
            Fetch.NoRelease -> finishUpToDate()
            is Fetch.Failed -> {
                // A failed check must never hide a good state we already had (a finished download, an offer).
                _state.value = if (before.update != null) before else UpdateState.CheckFailed(result.error)
            }
        }
    }

    private fun finishUpToDate() {
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last_success", now).apply()
        _lastCheckMs.value = now
        _state.value = UpdateState.UpToDate(now)
    }

    private fun onFound(update: AvailableUpdate, trigger: CheckTrigger, before: UpdateState) {
        val now = System.currentTimeMillis()
        prefs.edit().putLong("last_success", now).apply()
        _lastCheckMs.value = now
        if (UpdateRules.verdict(installedCode, update.versionCode) != UpdateVerdict.UPDATE_AVAILABLE) {
            // Equal: nothing to do. Older: never offer a downgrade.
            finishUpToDate()
            return
        }
        val known = before.update
        _state.value = if (known != null && known.versionCode == update.versionCode &&
            (before is UpdateState.Ready || before is UpdateState.NeedsAuthorization)
        ) before else UpdateState.Available(update)
        downloader.cleanup(installedCode, update.versionCode)
        val automatic = trigger == CheckTrigger.LAUNCH
        val show = if (automatic) {
            UpdateRules.shouldPrompt(
                now, installedCode, update.versionCode,
                prefs.getLong("snoozed_code", 0L), prefs.getLong("snooze_until", 0L), isPlaying(),
            )
        } else {
            trigger == CheckTrigger.MANUAL
        }
        if (show) _prompt.value = update
    }

    // ---- Dialog ----

    /** Opens the update dialog for whatever update is current (from Settings). */
    fun openPrompt() {
        _state.value.update?.let { _prompt.value = it }
    }

    /** "Remind me later", Back, or closing the dialog: stay quiet for the chosen interval. */
    fun postpone() {
        val u = _prompt.value ?: return
        _prompt.value = null
        if (_state.value is UpdateState.Available || _state.value is UpdateState.Ready) {
            prefs.edit()
                .putLong("snoozed_code", u.versionCode)
                .putLong("snooze_until", UpdateRules.remindAtMs(System.currentTimeMillis(), HipoSettings.updateRemind.value))
                .apply()
        }
    }

    // ---- Downloading, verifying, installing ----

    /** "Update now" (or Retry). Safe to press repeatedly: only one download ever runs. */
    fun startUpdate() {
        if (job?.isActive == true) return
        val current = _state.value
        val update = current.update ?: return
        when (current) {
            is UpdateState.Ready, is UpdateState.NeedsAuthorization -> { install(); return }
            is UpdateState.Installing, is UpdateState.Downloading, is UpdateState.Verifying -> return
            else -> Unit
        }
        job = scope.launch {
            _state.value = UpdateState.Downloading(update, 0, update.apkSize)
            val file = try {
                downloader.download(update) { done, total ->
                    _state.value = UpdateState.Downloading(update, done, total)
                }
            } catch (e: UpdateException) {
                Log.w(UPDATE_TAG, "download failed: ${e.error} ${e.message}")
                _state.value = UpdateState.DownloadFailed(update, e.error)
                return@launch
            }
            _state.value = UpdateState.Verifying(update)
            val error = verify(update, file)
            if (error != null) {
                Log.w(UPDATE_TAG, "verification failed: $error")
                downloader.delete(update)
                _state.value = UpdateState.VerificationFailed(update, error)
                return@launch
            }
            _state.value = UpdateState.Ready(update, file)
            // Only open the installer when HipoTV is in front, never over the full-screen player.
            if (foreground) openInstaller(update, file)
        }
    }

    /** Stops a running download. The partial file stays so the next attempt can resume it. */
    fun cancelDownload() {
        val current = _state.value
        if (current is UpdateState.Downloading) {
            job?.cancel()
            _state.value = UpdateState.Available(current.update)
        }
    }

    /**
     * Every check that must pass before Android's installer is shown, in order: the file's SHA-256 against the
     * one published for this release, then the package, version and signing certificate of the APK itself.
     */
    private suspend fun verify(update: AvailableUpdate, file: File): UpdateError? {
        if (!file.isFile || file.length() != update.apkSize) return UpdateError.INVALID_APK
        val actual = downloader.sha256(file)
        if (!UpdateRules.checksumMatches(actual, update.sha256)) {
            Log.w(UPDATE_TAG, "checksum mismatch: got $actual, expected ${update.sha256}")
            return UpdateError.CHECKSUM
        }
        val archive = UpdateInstaller.archiveFacts(context, file)
        return UpdateRules.checkArchive(UpdateInstaller.installedFacts(context), archive, update)
    }

    /** Opens Android's installer for a verified file, after checking it once more. */
    fun install() {
        val current = _state.value
        val update = current.update ?: return
        val file = when (current) {
            is UpdateState.Ready -> current.file
            is UpdateState.NeedsAuthorization -> current.file
            is UpdateState.Installing -> current.file
            else -> return
        }
        if (job?.isActive == true) return
        job = scope.launch { openInstaller(update, file) }
    }

    private suspend fun openInstaller(update: AvailableUpdate, file: File) {
        // The file has been sitting on disk since it was verified; check it again right before use.
        val error = verify(update, file)
        if (error != null) {
            Log.w(UPDATE_TAG, "re-verification failed: $error")
            downloader.delete(update)
            _state.value = UpdateState.VerificationFailed(update, error)
            return
        }
        if (!UpdateInstaller.canInstall(context)) {
            _state.value = UpdateState.NeedsAuthorization(update, file)
            return
        }
        _state.value = UpdateState.Installing(update, file)
        _prompt.value = null
        requests.trySend(UpdateInstaller.requestFor(context, file))
    }

    /** The result the system installer returned. A successful install replaces this process, so OK rarely arrives. */
    fun onInstallResult(resultCode: Int) {
        val current = _state.value as? UpdateState.Installing ?: return
        _state.value = when (resultCode) {
            Activity.RESULT_OK -> current
            Activity.RESULT_CANCELED -> UpdateState.Ready(current.update, current.file, UpdateError.CANCELLED)
            else -> UpdateState.Ready(current.update, current.file, UpdateError.INSTALL_FAILED)
        }
    }

    fun onInstallLaunchFailed(error: UpdateError) {
        val current = _state.value as? UpdateState.Installing ?: return
        _state.value = UpdateState.Ready(current.update, current.file, error)
    }

    /** Back from Android's "Install unknown apps" screen: continue if the user allowed it. */
    fun onResumed() {
        if (_state.value is UpdateState.NeedsAuthorization && foreground && UpdateInstaller.canInstall(context)) install()
    }

    /** Opens the Android screen that grants installation permission. */
    fun openInstallSettings(from: Context): Boolean = UpdateInstaller.openInstallSettings(from)

    private companion object {
        const val LAUNCH_DELAY_MS = 4_000L
    }
}
