package com.hipotv.player

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class HipoApp : Application(), ImageLoaderFactory {
    val db by lazy { AppDatabase.create(this) }

    /** Outlives activities so playback progress is saved even while one is closing. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun newImageLoader() = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .build()
}
