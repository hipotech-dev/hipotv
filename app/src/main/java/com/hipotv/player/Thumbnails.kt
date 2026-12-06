package com.hipotv.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

private const val WIDTH = 480
/** Hero banners and detail artwork fill the screen, so they need a sharper frame. */
private const val WIDTH_LARGE = 1280
private const val MAX_CACHE_BYTES = 150L * 1024 * 1024

/** Thumbnails kept as small files, so each video is decoded once rather than on every launch. */
object ThumbnailStore {
    // Decoding video frames is heavy; TV boxes cannot do many at once.
    private val decoders = Semaphore(2)
    /** Pictures that failed, with when. A failure expires, so a reconnected drive is tried again. */
    private val unreadable = ConcurrentHashMap<String, Long>()
    private const val RETRY_AFTER_MS = 120_000L

    private fun folder(context: Context) = File(context.cacheDir, "thumbnails")

    /**
     * The saved picture for [video], made now if needed. Null when no frame can be read. [large]
     * asks for the sharper size, kept as a separate file so both sizes stay cached.
     */
    suspend fun get(context: Context, video: Video, large: Boolean = false): File? = withContext(Dispatchers.IO) {
        val key = Rules.thumbnailKey(video.id, video.size) + if (large) "_l" else ""
        val target = File(folder(context), "$key.jpg")
        when {
            target.length() > 0 -> target
            unreadable[key]?.let { System.currentTimeMillis() - it < RETRY_AFTER_MS } == true -> null
            else -> decoders.withPermit {
                if (target.length() > 0) {
                    target
                } else {
                    val made = create(context, video, target, if (large) WIDTH_LARGE else WIDTH)
                    if (made == null) unreadable[key] = System.currentTimeMillis() else unreadable.remove(key)
                    made
                }
            }
        }
    }

    private fun create(context: Context, video: Video, target: File, width: Int): File? {
        val retriever = MediaMetadataRetriever()
        // Two cards can show the same video, so each attempt writes its own temporary file.
        val part = File(target.parentFile, "${target.name}.${System.nanoTime()}.part")
        try {
            retriever.setDataSource(context, Uri.parse(video.uri))
            val duration = if (video.duration > 0) video.duration else
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = retriever.getFrameAtTime(
                Rules.thumbnailMs(duration) * 1000,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            ) ?: return null
            val small = if (frame.width <= width) frame else {
                val height = (frame.height.toLong() * width / frame.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(frame, width, height, true)
            }
            target.parentFile?.mkdirs()
            part.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            // Free the bitmaps now; they can be several megabytes each on a TV box.
            if (small !== frame) frame.recycle()
            small.recycle()
            return if (part.renameTo(target)) target else null
        } catch (e: IOException) {
            Log.w("HipoTV", "Cannot save thumbnail for ${video.name}", e)
            return null
        } catch (e: RuntimeException) {
            Log.w("HipoTV", "Cannot read a frame of ${video.name}", e)
            return null
        } finally {
            part.delete()
            retriever.release()
        }
    }

    /** Removes the oldest pictures once the cache has grown past its limit. */
    fun trim(context: Context) {
        val files = folder(context).listFiles()?.toList() ?: return
        Rules.cacheExcess(files, MAX_CACHE_BYTES).forEach { it.delete() }
    }
}
