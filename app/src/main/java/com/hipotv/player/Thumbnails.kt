package com.hipotv.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val WIDTH = 480
/** Hero banners and detail artwork fill the screen, so they need a sharper frame. */
private const val WIDTH_LARGE = 1280
private const val MAX_CACHE_BYTES = 150L * 1024 * 1024

/** Thumbnails kept as small files, so each video is decoded once rather than on every launch. */
object ThumbnailStore {
    // Decoding video frames is heavy; TV boxes cannot do many at once.
    private val decoders = Semaphore(2)

    /** Frames being decoded right now. A video that is about to start waits for these to finish, see [awaitIdle]. */
    private val active = MutableStateFlow(0)

    /** Returns when no thumbnail is being decoded. A decode in progress holds a hardware decoder the player may need. */
    suspend fun awaitIdle() {
        if (active.value == 0) return
        active.first { it == 0 }
    }
    /** Pictures that failed, with when. A failure expires, so a reconnected drive is tried again. */
    private val unreadable = ConcurrentHashMap<String, Long>()
    private const val RETRY_AFTER_MS = 120_000L

    /** The size limit used to be enforced only at launch, so a long session could grow the cache without bound. */
    private const val TRIM_EVERY = 40
    private val created = AtomicInteger()

    /**
     * App-private storage that Android does not empty on its own. They used to live in cacheDir, which the system
     * clears under storage pressure and the user clears with "Clear cache": every picture then had to be decoded
     * again from a video, on a TV box, while the user waited. The size limit below keeps this folder bounded.
     */
    private fun folder(context: Context) = File(context.filesDir, "thumbnails")

    /** While a video is playing, thumbnails are made one at a time so playback keeps its hardware decoder and the drive. */
    private val whilePlaying = Mutex()

    /** A picture being made right now, by cache key. A second card asking for it waits for the first instead of decoding it again. */
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<File?>>()

    /** Forget which pictures failed, e.g. after a drive was plugged back in. */
    fun clearFailures() = unreadable.clear()

    /**
     * Moves pictures from the old cache folder, once. Renames are cheap and atomic on the same volume; whatever
     * cannot be moved is simply made again on demand. Off the main thread.
     */
    fun adoptLegacy(context: Context) {
        val old = File(context.cacheDir, "thumbnails")
        val list = old.listFiles() ?: return
        val target = folder(context).also { it.mkdirs() }
        for (f in list) {
            if (ThumbnailCache.isPart(f)) { f.delete(); continue }
            val dest = File(target, f.name)
            if (dest.exists() || !f.renameTo(dest)) f.delete()
        }
        old.delete()
    }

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
            else -> {
                val mine = CompletableDeferred<File?>()
                val running = inFlight.putIfAbsent(key, mine)
                if (running != null) return@withContext running.await()
                var made: File? = null
                try {
                    made = produce(context, video, target, key, large)
                    made
                } finally {
                    // Complete with null if this caller was cancelled: waiters then try again on their next request.
                    mine.complete(made)
                    inFlight.remove(key)
                }
            }
        }
    }

    private suspend fun produce(context: Context, video: Video, target: File, key: String, large: Boolean): File? {
        // A video that is starting comes first: no new frame is decoded until it is up. Nothing is marked
        // unreadable for waiting, and no thread is held while waiting.
        PlaybackPriority.awaitQuiet()
        return decoders.withPermit {
            PlaybackPriority.awaitQuiet()
            if (target.length() > 0) return@withPermit target
            // While a picture is playing, one thumbnail at a time: two extra hardware decoders beside the player is how
            // a weak TV box drops frames or loses the player's decoder.
            val lane = if (PlaybackPriority.videoPlaying) whilePlaying else null
            if (lane != null) lane.lock()
            try {
                PlaybackPriority.awaitQuiet()
                if (target.length() > 0) return@withPermit target
                active.update { it + 1 }
                try {
                    val made = create(context, video, target, if (large) WIDTH_LARGE else WIDTH)
                    if (made == null) unreadable[key] = System.currentTimeMillis() else unreadable.remove(key)
                    if (made != null && created.incrementAndGet() % TRIM_EVERY == 0) trim(context)
                    made
                } finally {
                    active.update { it - 1 }
                }
            } finally {
                lane?.unlock()
            }
        }
    }

    private fun create(context: Context, video: Video, target: File, width: Int): File? {
        val retriever = MediaMetadataRetriever()
        // Two cards can show the same video, so each attempt writes its own temporary file.
        val part = File(target.parentFile, "${target.name}.${System.nanoTime()}.part")
        var frame: Bitmap? = null
        var small: Bitmap? = null
        try {
            retriever.setDataSource(context, Uri.parse(video.uri))
            val duration = if (video.duration > 0) video.duration else
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val full = retriever.getFrameAtTime(
                Rules.thumbnailMs(duration) * 1000,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            ) ?: return null
            frame = full
            val scaled = if (full.width <= width) full else {
                val height = (full.height.toLong() * width / full.width).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(full, width, height, true)
            }
            small = scaled
            target.parentFile?.mkdirs()
            part.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            return if (part.renameTo(target)) target else null
        } catch (e: IOException) {
            AppLog.w("HipoTV", "Cannot save thumbnail for ${LogRedactor.code(video.id)}", e)
            return null
        } catch (e: RuntimeException) {
            AppLog.w("HipoTV", "Cannot read a frame of ${LogRedactor.code(video.id)}", e)
            return null
        } finally {
            // Free the bitmaps on every path, including a failed write; they can be several megabytes each on a TV box.
            val s = small
            val f = frame
            if (s != null && s !== f) s.recycle()
            f?.recycle()
            part.delete()
            retriever.release()
        }
    }

    /** Removes the oldest pictures once the cache has grown past its limit. */
    fun trim(context: Context) {
        val files = folder(context).listFiles()?.toList() ?: return
        ThumbnailCache.stalePartFiles(files, System.currentTimeMillis()).forEach { it.delete() }
        Rules.cacheExcess(files.filterNot { ThumbnailCache.isPart(it) }, MAX_CACHE_BYTES).forEach { it.delete() }
    }
}

/** Housekeeping rules for the thumbnail folder, free of Android types so they can be unit tested. */
object ThumbnailCache {
    /** A temporary file this old belongs to a process that died while writing it. */
    const val STALE_PART_MS = 10 * 60_000L

    fun isPart(file: File) = file.name.endsWith(".part")

    /**
     * Unfinished files left behind by a crash or a killed process. Recent ones are kept: a decode may be
     * writing them right now, and deleting it would make that picture fail for no reason.
     */
    fun stalePartFiles(files: List<File>, now: Long): List<File> =
        files.filter { isPart(it) && now - it.lastModified() > STALE_PART_MS }
}
