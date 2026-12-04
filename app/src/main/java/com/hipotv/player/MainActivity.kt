package com.hipotv.player

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private val handler = Handler(Looper.getMainLooper())
    private val rescan = Runnable { model.scan() }
    private val resumes = mutableIntStateOf(0)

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
                resumeCount = resumes.intValue,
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
            if (model.scanner.hasPermission()) model.scan() else askPermission.launch(model.scanner.permission)
        }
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
