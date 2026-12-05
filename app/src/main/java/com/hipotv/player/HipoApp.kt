package com.hipotv.player

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class HipoApp : Application() {
    val db by lazy { AppDatabase.create(this) }

    /** Outlives activities so playback progress is saved even while one is closing. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        scope.launch { ThumbnailStore.trim(this@HipoApp) }
    }
}
