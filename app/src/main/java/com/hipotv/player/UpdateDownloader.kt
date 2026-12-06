package com.hipotv.player

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Downloads the update APK into the app's private cache, resuming a partial file when the server allows.
 * It uses plain HTTPS reads on the IO dispatcher: no wake lock, no foreground service and no player or audio
 * focus involvement, so a download cannot disturb playback beyond the network bandwidth it uses.
 */
internal class UpdateDownloader(context: Context) {
    val dir = File(context.cacheDir, "updates")

    fun finalFile(u: AvailableUpdate) = File(dir, "HipoTV-${u.versionCode}.apk")
    private fun partFile(u: AvailableUpdate) = File(dir, "HipoTV-${u.versionCode}.apk.part")

    /** Returns the completed file. Throws [UpdateException]; cancellation keeps the partial file for a later resume. */
    suspend fun download(u: AvailableUpdate, onProgress: (done: Long, total: Long) -> Unit): File =
        withContext(Dispatchers.IO) {
            if (!dir.isDirectory && !dir.mkdirs()) throw UpdateException(UpdateError.STORAGE, "cannot create ${dir.path}")
            val done = finalFile(u)
            if (done.isFile && done.length() == u.apkSize) {
                onProgress(u.apkSize, u.apkSize)
                return@withContext done
            }
            done.delete()
            val part = partFile(u)
            var have = if (part.isFile) part.length() else 0L
            if (have > u.apkSize) {
                part.delete()
                have = 0
            }
            val need = UpdateRules.requiredFreeBytes(u.apkSize, have)
            if (dir.usableSpace < need) throw UpdateException(UpdateError.STORAGE, "free ${dir.usableSpace}, need $need")

            try {
                transfer(u, part, have, onProgress)
            } catch (e: IOException) {
                Log.w(UPDATE_TAG, "download failed: ${e.javaClass.simpleName} ${e.message}")
                val full = e.message.orEmpty().contains("ENOSPC") || e.message.orEmpty().contains("No space left")
                throw UpdateException(if (full) UpdateError.STORAGE else UpdateError.DOWNLOAD, e.toString(), e)
            }
            if (part.length() != u.apkSize) {
                part.delete()
                throw UpdateException(UpdateError.DOWNLOAD, "size ${part.length()} instead of ${u.apkSize}")
            }
            if (!part.renameTo(done)) throw UpdateException(UpdateError.STORAGE, "cannot move the finished file")
            done
        }

    private suspend fun transfer(u: AvailableUpdate, part: File, startAt: Long, onProgress: (Long, Long) -> Unit) {
        var have = startAt
        val headers = HashMap<String, String>()
        headers["Accept"] = "application/octet-stream"
        if (have > 0) headers["Range"] = "bytes=$have-"
        val conn = UpdateHttp.open(u.apkUrl, headers)
        try {
            val code = conn.responseCode
            if (code == 416) {
                // The partial file does not fit what the server has. Start again.
                part.delete()
                throw IOException("server rejected the resume range")
            }
            if (code != 200 && code != 206) throw IOException("http $code")
            val resumed = code == 206 && have > 0 &&
                conn.getHeaderField("Content-Range").orEmpty().startsWith("bytes $have-")
            if (!resumed) have = 0
            val expected = u.apkSize - have
            val announced = conn.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
            if (announced > 0 && announced != expected) throw IOException("server announced $announced bytes, expected $expected")

            var lastReport = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part, resumed).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        have += n
                        if (have > u.apkSize) throw IOException("more data than the release announced")
                        val now = System.currentTimeMillis()
                        if (now - lastReport >= 250) {
                            lastReport = now
                            kotlin.coroutines.coroutineContext.ensureActive()
                            onProgress(have, u.apkSize)
                        }
                    }
                    out.fd.sync()
                }
            }
            onProgress(have, u.apkSize)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun sha256(file: File): String = withContext(Dispatchers.IO) { Hashing.sha256(file) }

    /**
     * Removes downloads that are no longer useful: anything not for [keep], or, with no [keep], anything
     * not newer than the installed version. Called at launch and after a download fails verification.
     */
    fun cleanup(installedCode: Long, keep: Long?) {
        val files = dir.listFiles() ?: return
        for (f in files) {
            val code = Regex("^HipoTV-(\\d+)\\.apk(\\.part)?$").matchEntire(f.name)?.groupValues?.get(1)?.toLongOrNull()
            val useful = code != null && code > installedCode && (keep == null || code == keep)
            if (!useful) f.delete()
        }
    }

    fun delete(u: AvailableUpdate) {
        finalFile(u).delete()
        partFile(u).delete()
    }
}
