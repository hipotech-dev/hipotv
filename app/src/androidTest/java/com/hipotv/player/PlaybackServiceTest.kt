@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs on a device or emulator. Two controllers connect to the same session and must see one queue,
 * which is the guarantee the full-screen player and mini-player rely on. Nothing is played.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackServiceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val main = Handler(Looper.getMainLooper())

    private fun connect(): MediaController {
        val token = SessionToken(context, ComponentName(context, HipoPlaybackService::class.java))
        var future: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
        main.post { future = MediaController.Builder(context, token).buildAsync() }
        while (future == null) Thread.sleep(20)
        return future!!.get(10, TimeUnit.SECONDS)
    }

    private fun onMain(block: () -> Unit) {
        val latch = java.util.concurrent.CountDownLatch(1)
        main.post { try { block() } finally { latch.countDown() } }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
    }

    @Test fun twoControllersShareOneQueue() {
        val a = connect()
        val b = connect()
        onMain {
            a.setMediaItems(listOf(item("one"), item("two"), item("three")), 1, 0)
            a.shuffleModeEnabled = false
            a.repeatMode = Player.REPEAT_MODE_ALL
        }
        Thread.sleep(500)
        onMain {
            assertEquals(3, b.mediaItemCount)
            assertEquals("two", b.currentMediaItem?.mediaId)
            assertEquals(Player.REPEAT_MODE_ALL, b.repeatMode)
            b.seekToNextMediaItem()
        }
        Thread.sleep(500)
        onMain {
            assertEquals("three", a.currentMediaItem?.mediaId)
            a.clearMediaItems()
            a.release()
            b.release()
        }
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri("file:///nonexistent/$id.mp4").build()
}
