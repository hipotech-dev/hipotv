package com.hipotv.player

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Verifies candidates against the real file: first bytes, then Android's media extractor.
 * Works for file paths and content URIs. Each probe is bounded by [timeoutMs] and always
 * releases its extractor.
 */
class AndroidMediaVerifier(
    private val context: Context,
    private val timeoutMs: Long = 8_000,
) : MediaVerifier {

    // A native extractor stuck on a failing USB read cannot be interrupted, so its thread stays blocked. The pool is
    // bounded (the scan runs three probes at once, plus one spare) and the breaker below stops sending work to a
    // volume that keeps timing out, so blocked threads cannot pile up without limit.
    private val pool = ThreadPoolExecutor(
        POOL_SIZE, POOL_SIZE, 30, TimeUnit.SECONDS, LinkedBlockingQueue(),
    ) { r -> Thread(r, "hipo-probe").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }

    private val breaker = ProbeBreaker()

    override suspend fun verify(entry: ScanEntry): Verdict {
        val uri = Uri.parse(entry.uri)
        val header = readHeader(uri) ?: return Verdict(Validation.UNREADABLE)
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: entry.mime
        return when (val pre = MediaFileValidator.precheck(entry.name, mime, header)) {
            is Precheck.Reject -> Verdict(Validation.NOT_VIDEO, mime.orEmpty())
            is Precheck.Probe -> MediaFileValidator.verdict(pre, mime, probe(uri, entry.volume))
        }
    }

    /** First bytes of the file, or null when it cannot be read (gone, disconnected, no access). */
    private fun readHeader(uri: Uri): ByteArray? = try {
        val stream = if (uri.scheme == "file") java.io.File(uri.path.orEmpty()).inputStream()
        else context.contentResolver.openInputStream(uri)
        stream?.use { s ->
            val buf = ByteArray(MediaFileValidator.HEADER_BYTES)
            var n = 0
            while (n < buf.size) {
                val r = s.read(buf, n, buf.size - n)
                if (r < 0) break
                n += r
            }
            buf.copyOf(n)
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    private fun probe(uri: Uri, volume: String): ProbeData? {
        // This volume keeps timing out: do not queue more work behind blocked threads. The file reads as
        // UNREADABLE for now, which the scan keeps as "retry later" and never hides a video that verified before.
        if (!breaker.allow(volume)) return null
        val task = pool.submit(Callable { inspect(uri) })
        return try {
            task.get(timeoutMs, TimeUnit.MILLISECONDS).also { breaker.succeeded(volume) }
        } catch (e: TimeoutException) {
            task.cancel(true)
            breaker.timedOut(volume)
            null
        } catch (e: ExecutionException) {
            null
        } catch (e: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            null
        }
    }

    private fun inspect(uri: Uri): ProbeData? {
        val extractor = MediaExtractor()
        try {
            if (uri.scheme == "file") extractor.setDataSource(uri.path.orEmpty())
            else extractor.setDataSource(context, uri, null)

            var video: MediaFormat? = null
            var audio = 0
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (m.startsWith("video/") && video == null) video = f
                else if (m.startsWith("audio/")) audio++
            }
            val format: MediaFormat = video ?: return ProbeData(hasVideo = false, audioTracks = audio)

            fun int(key: String) = if (format.containsKey(key)) format.getInteger(key) else 0
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0
            return ProbeData(
                hasVideo = true,
                videoMime = format.getString(MediaFormat.KEY_MIME).orEmpty(),
                width = int(MediaFormat.KEY_WIDTH),
                height = int(MediaFormat.KEY_HEIGHT),
                durationMs = duration,
                audioTracks = audio,
                decoderAvailable = hasDecoder(format),
            )
        } catch (e: Exception) {
            return null
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** False only when the codec list positively has no decoder, so a lookup failure never hides a video. */
    private fun hasDecoder(format: MediaFormat): Boolean = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format) != null
    } catch (e: Exception) {
        true
    }

    private companion object {
        const val POOL_SIZE = 4
    }
}

/**
 * Stops probing a volume after repeated timeouts, for a cooldown. Without it a drive that hangs every read would
 * make each remaining file wait the full timeout and leave a blocked thread behind. After the cooldown one more
 * timeout closes it again at once. Free of Android types so it can be unit tested.
 */
class ProbeBreaker(
    private val threshold: Int = 5,
    private val cooldownMs: Long = 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class State { var strikes = 0; var openUntil = 0L }

    private val states = HashMap<String, State>()

    @Synchronized fun allow(volume: String): Boolean {
        val s = states[volume] ?: return true
        return clock() >= s.openUntil
    }

    @Synchronized fun timedOut(volume: String) {
        val s = states.getOrPut(volume) { State() }
        s.strikes++
        if (s.strikes >= threshold) {
            s.openUntil = clock() + cooldownMs
            s.strikes = threshold - 1
        }
    }

    @Synchronized fun succeeded(volume: String) {
        states.remove(volume)
    }
}
