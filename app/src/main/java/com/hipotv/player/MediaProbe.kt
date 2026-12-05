package com.hipotv.player

import android.content.Context
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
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

    // Daemon threads, grown on demand: a probe stuck on a failing USB read cannot starve the scan.
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "hipo-probe").apply { isDaemon = true } }

    override suspend fun verify(entry: ScanEntry): Verdict {
        val uri = Uri.parse(entry.uri)
        val header = readHeader(uri) ?: return Verdict(Validation.UNREADABLE)
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: entry.mime
        return when (val pre = MediaFileValidator.precheck(entry.name, mime, header)) {
            is Precheck.Reject -> Verdict(Validation.NOT_VIDEO, mime.orEmpty())
            is Precheck.Probe -> MediaFileValidator.verdict(pre, mime, probe(uri))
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

    private fun probe(uri: Uri): ProbeData? {
        val task = pool.submit(Callable { inspect(uri) })
        return try {
            task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            task.cancel(true)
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
}
