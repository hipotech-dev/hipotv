@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real service, real MediaController, real ExoPlayer decoding a generated WAV (audio decodes on every
 * device, so these need no media files). They prove session behaviour: that connecting, disconnecting
 * and reconnecting screens never pause, reset or replace what is playing, and that Exit really ends it.
 *
 * NOT covered here, because it needs a real video file and a display: decoder output and first-frame
 * rendering on a surface. Check those on the TV (see the checklist in ENGINEERING_REPORT.md).
 * Written for a device or emulator; they have not been run in the authoring environment.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackRegressionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var wav: File

    @Before fun setUp() {
        PlaybackLog.clear()
        // 60 s of 8 kHz silence: long enough that nothing ends during a test.
        wav = File(context.cacheDir, "silence.wav").also { it.writeBytes(silentWav(seconds = 60)) }
    }

    @After fun tearDown() = onMain { HipoPlaybackService.shutdown(context) }

    private fun silentWav(seconds: Int): ByteArray {
        val rate = 8000
        val data = ByteArray(rate * seconds * 2)
        val b = ByteBuffer.allocate(44 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray()).put("fmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        b.put("data".toByteArray()).putInt(data.size).put(data)
        return b.array()
    }

    private fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri(wav.toURI().toString()).build()

    private fun connect(): MediaController {
        val token = SessionToken(context, ComponentName(context, HipoPlaybackService::class.java))
        var future: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
        main.post { future = MediaController.Builder(context, token).buildAsync() }
        while (future == null) Thread.sleep(20)
        return future!!.get(10, TimeUnit.SECONDS)
    }

    private fun onMain(block: () -> Unit) {
        val latch = CountDownLatch(1)
        main.post { try { block() } finally { latch.countDown() } }
        assertTrue(latch.await(10, TimeUnit.SECONDS))
    }

    private fun <T> read(block: () -> T): T {
        var out: T? = null
        onMain { out = block() }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    private fun waitFor(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (read(cond)) return
            Thread.sleep(50)
        }
        throw AssertionError("condition not met in ${timeoutMs}ms")
    }

    private fun startPlaying(c: MediaController, ids: List<String>, index: Int = 0) {
        onMain {
            c.setMediaItems(ids.map(::item), index, 0)
            c.prepare()
            c.play()
        }
        waitFor { c.isPlaying }
    }

    @Test fun aSecondScreenConnectingDoesNotPauseOrResetPlayback() {
        val a = connect()
        startPlaying(a, listOf("one", "two"))
        Thread.sleep(1500)
        val before = read { a.currentPosition }
        val b = connect() // a new screen appears
        Thread.sleep(500)
        assertTrue("still playing", read { a.isPlaying && b.isPlaying })
        assertEquals("one", read { b.currentMediaItem?.mediaId })
        assertTrue("position kept, not reset to zero", read { b.currentPosition } >= before)
        assertTrue(UnexpectedPauseDetector.findAll(PlaybackLog.recent()).isEmpty())
        onMain { a.release(); b.release() }
    }

    @Test fun releasingAScreensControllerLeavesPlaybackRunningAndReconnectingFindsIt() {
        val a = connect()
        startPlaying(a, listOf("one", "two", "three"), index = 1)
        Thread.sleep(1500)
        val before = read { a.currentPosition }
        onMain { a.release() } // the screen goes away
        Thread.sleep(1000)
        val b = connect() // another screen reconnects to the same session, not a new player
        assertTrue(read { b.isPlaying })
        assertEquals("two", read { b.currentMediaItem?.mediaId })
        assertEquals(3, read { b.mediaItemCount })
        assertTrue("position not reset", read { b.currentPosition } >= before)
        onMain { b.release() }
    }

    @Test fun repeatModeShuffleAndQueueSurviveReconnect() {
        val a = connect()
        startPlaying(a, listOf("one", "two"))
        onMain { a.repeatMode = Player.REPEAT_MODE_ALL; a.shuffleModeEnabled = true }
        Thread.sleep(300)
        onMain { a.release() }
        val b = connect()
        assertEquals(Player.REPEAT_MODE_ALL, read { b.repeatMode })
        assertTrue(read { b.shuffleModeEnabled })
        assertEquals(2, read { b.mediaItemCount })
        onMain { b.release() }
    }

    @Test fun rapidConnectAndReleaseNeverDisturbsPlayback() {
        val a = connect()
        startPlaying(a, listOf("one"))
        repeat(15) {
            val c = connect()
            onMain { c.release() }
        }
        assertTrue(read { a.isPlaying })
        assertEquals("one", read { a.currentMediaItem?.mediaId })
        assertTrue(UnexpectedPauseDetector.findAll(PlaybackLog.recent()).isEmpty())
        onMain { a.release() }
    }

    @Test fun explicitExitStopsPlaybackAndClearsTheQueue() {
        val a = connect()
        startPlaying(a, listOf("one", "two"))
        onMain { HipoPlaybackService.shutdown(context) }
        waitFor { !a.isPlaying || !a.isConnected }
        assertFalse("audio cannot continue after Exit", read { a.isConnected && a.isPlaying })
        assertFalse("the saved queue is forgotten", context.getSharedPreferences("player", Context.MODE_PRIVATE).contains("queue"))
        waitFor { !HipoPlaybackService.isRunning() }
    }

    @Test fun aFreshConnectionAfterExitStartsWithNothingLoaded() {
        val a = connect()
        startPlaying(a, listOf("one"))
        onMain { HipoPlaybackService.shutdown(context) }
        waitFor { !HipoPlaybackService.isRunning() }
        val b = connect()
        assertEquals(0, read { b.mediaItemCount })
        assertFalse(read { b.isPlaying })
        onMain { b.release() }
    }
}
