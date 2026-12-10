package com.hipotv.player

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class HipoApp : Application() {
    val db by lazy { AppDatabase.create(this) }

    /** The one connection to the playback service, shared by the player screen and the mini-player. */
    val playback by lazy { PlaybackManager(this) }

    /** Outlives activities so playback progress is saved even while one is closing. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Checks GitHub Releases for a newer HipoTV. It never touches [playback]; it only asks whether it is playing. */
    internal val updates by lazy { UpdateManager(this, scope) { playback.state.value.playing } }

    override fun onCreate() {
        super.onCreate()
        HipoSettings.init(this)
        AppLog.debugProvider = { BuildConfig.DEBUG || HipoSettings.debugLogging.value }
        scope.launch {
            ThumbnailStore.adoptLegacy(this@HipoApp)
            ThumbnailStore.trim(this@HipoApp)
        }
    }
}
