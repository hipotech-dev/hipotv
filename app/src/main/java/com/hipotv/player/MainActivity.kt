package com.hipotv.player

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val model: MainViewModel by viewModels()
    private val filesModel: FilesViewModel by viewModels()
    private val handler = Handler(Looper.getMainLooper())
    private val rescan = Runnable { model.scan() }
    private val resumes = mutableIntStateOf(0)
    /** Counts launches from the launcher into an already running app, so the screen can reset to Home. */
    private val launches = mutableIntStateOf(0)

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) toast("Permission denied. You can still add folders.")
        model.scan()
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            model.scan()
        }
    }

    private val askWrite = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.scan() else toast("Permission denied. The file manager cannot open storage.")
    }

    private var afterConsent: (() -> Unit)? = null
    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == RESULT_OK) afterConsent?.invoke()
        afterConsent = null
    }
    private val files by lazy {
        FileOps(this, model, ::toast) { sender, action ->
            afterConsent = action
            consent.launch(IntentSenderRequest.Builder(sender).build())
        }
    }

    private val storageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            toast(
                if (intent.action == Intent.ACTION_MEDIA_MOUNTED) "Storage connected. Scanning..."
                else "Storage removed. Updating library..."
            )
            // Android needs a few seconds to index a newly mounted drive.
            handler.removeCallbacks(rescan)
            handler.postDelayed(rescan, 5000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HipoScreen(
                model = model,
                files = filesModel,
                resumeCount = resumes.intValue,
                launchCount = launches.intValue,
                onPlay = { list, video, shuffle, start -> PlayerActivity.start(this, list, video, shuffle, start) },
                onRename = { video, name -> files.rename(video, name) },
                onDelete = { video -> files.delete(video) },
                onGrant = { askPermission.launch(model.scanner.permission) },
                onAddFolder = {
                    try {
                        pickFolder.launch(null)
                    } catch (e: ActivityNotFoundException) {
                        toast("This TV has no system folder picker.")
                    }
                },
                onGrantFiles = ::grantFileAccess,
                onExit = ::exitApp,
                onLeave = ::leaveApp,
            )
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(this, storageReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (savedInstanceState == null) {
            if (model.scanner.hasPermission()) {
                if (HipoSettings.autoScan.value) model.scan()
            } else {
                askPermission.launch(model.scanner.permission)
            }
        }
    }

    /** Android 11 and newer grant "All files access" on a settings screen, not in a dialog. */
    private fun grantFileAccess() {
        if (Build.VERSION.SDK_INT < 30) {
            askWrite.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        val screens = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        for (screen in screens) {
            try {
                startActivity(screen)
                return
            } catch (e: ActivityNotFoundException) {
                Log.w("HipoTV", "No settings screen for ${screen.action}", e)
            }
        }
        toast("This TV has no screen for this setting. See the instructions shown.")
    }

    /**
     * The explicit Exit (Settings). Ends everything: playback stops, the queue is cleared and forgotten,
     * the notification goes, the service and the player are released, and the whole task is closed. No
     * process killing; the app simply has nothing left running. Android HOME never comes here.
     */
    private fun exitApp() {
        PlaybackLog.ui("MainActivity", "explicit exit")
        (application as HipoApp).playback.shutdown("settings exit")
        finishAndRemoveTask()
    }

    /**
     * Back twice on Home. It leaves the app the way Back always does and does not end playback unless
     * the user's "keep playing" setting is off.
     */
    private fun leaveApp() {
        PlaybackLog.ui("MainActivity", "leave by back")
        if (!PlaybackSettings.continueInBackground(this)) (application as HipoApp).playback.shutdown("back exit")
        finishAffinity()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Opened again from the launcher (not from Recents): start clean.
        val fromLauncher = intent.action == Intent.ACTION_MAIN &&
            (intent.hasCategory(Intent.CATEGORY_LAUNCHER) || intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (fromLauncher && !fromHistory) launches.intValue++
    }

    override fun onStart() {
        super.onStart()
        // Attach the mini-player to a session that may already be playing (started earlier, or by a media
        // button). Idempotent: it never starts a second player.
        (application as HipoApp).playback.connect()
    }

    override fun onResume() {
        super.onResume()
        resumes.intValue++
    }

    override fun onDestroy() {
        handler.removeCallbacks(rescan)
        unregisterReceiver(storageReceiver)
        super.onDestroy()
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
}
