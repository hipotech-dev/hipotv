@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * How the player reads a file.
 *
 * Videos are stored as content:// addresses (MediaStore, or a document on a USB drive). Reading them through
 * the content resolver goes through an extra layer that some TV boxes handle badly: loads that hang and seeks
 * that never finish, for files other players open at once. Other players read the real file path. So this
 * resolves the address to the path at the moment the player opens the file, and reads the file directly.
 *
 * The content resolver stays the fallback: when no readable path exists, or when playback recovery
 * [toggle]s a file, because it stalled the way it was being read.
 */
object PlaybackSources {
    /** Addresses that must be read through the content resolver. */
    private val contentOnly: MutableSet<String> = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val pathCache = ConcurrentHashMap<String, String>()

    fun directEnabled(uri: String): Boolean = uri !in contentOnly

    /** Reads [uri] the other way from now on. Returns true when it will now be read directly. */
    fun toggle(uri: String): Boolean =
        if (contentOnly.remove(uri)) true else { contentOnly.add(uri); false }

    /** Forget every per-file choice, e.g. after a drive was reconnected. */
    fun resetChoices() {
        contentOnly.clear()
        pathCache.clear()
    }

    fun dataSourceFactory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        return ResolvingDataSource.Factory(
            DefaultDataSource.Factory(app),
            object : ResolvingDataSource.Resolver {
                override fun resolveDataSpec(dataSpec: DataSpec): DataSpec = resolve(app, dataSpec)
            },
        )
    }

    private fun resolve(context: Context, spec: DataSpec): DataSpec {
        val uri = spec.uri
        if (uri.scheme != "content") return spec
        val key = uri.toString()
        if (!directEnabled(key)) {
            PlaybackLog.player("source", "content resolver (chosen) uri=$key")
            return spec
        }
        val path = pathFor(context, uri)
        if (path == null) {
            PlaybackLog.player("source", "content resolver (no readable path) uri=$key")
            return spec
        }
        PlaybackLog.player("source", "direct path=$path")
        return spec.withUri(Uri.fromFile(File(path)))
    }

    /** The readable file behind [uri], or null. Runs on the loading thread, where a short query is fine. */
    internal fun pathFor(context: Context, uri: Uri): String? {
        val key = uri.toString()
        val cached = pathCache[key]
        if (cached != null) {
            // A drive can leave between two plays, so the cached path is checked again.
            return cached.takeIf { readable(File(it)) } ?: run { pathCache.remove(key); null }
        }
        val file = try {
            lookup(context, uri)
        } catch (e: Exception) {
            null
        }
        if (file == null || !readable(file)) return null
        pathCache[key] = file.path
        return file.path
    }

    private fun readable(file: File) = try {
        file.isFile && file.canRead()
    } catch (e: SecurityException) {
        false
    }

    private fun lookup(context: Context, uri: Uri): File? {
        if (uri.authority == EXTERNAL_STORAGE_DOCS && DocumentsContract.isDocumentUri(context, uri)) {
            val docId = DocumentsContract.getDocumentId(uri)
            val volume = docId.substringBefore(':')
            val relative = docId.substringAfter(':', "")
            if (relative.isEmpty()) return null
            @Suppress("DEPRECATION")
            val root = if (volume.equals("primary", ignoreCase = true)) Environment.getExternalStorageDirectory()
            else File("/storage/$volume")
            return File(root, relative)
        }
        if (uri.authority == MediaStore.AUTHORITY) {
            @Suppress("DEPRECATION")
            val column = MediaStore.MediaColumns.DATA
            context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0)?.takeIf { it.isNotEmpty() }?.let(::File)
            }
        }
        return null
    }

    private const val EXTERNAL_STORAGE_DOCS = "com.android.externalstorage.documents"
}

/**
 * Asks, before a video replaces the session, whether its file can be opened at all. A USB drive that was pulled
 * or a document whose permission is gone answers at once with an exception; a slow drive may not answer in time,
 * and a slow drive is not a missing one, so a timeout is not a verdict.
 */
internal object MediaAvailability {
    enum class Result { AVAILABLE, UNAVAILABLE, UNKNOWN }

    private const val TIMEOUT_MS = 3_000L

    suspend fun check(context: Context, uri: String): Result {
        val verdict = kotlinx.coroutines.withTimeoutOrNull(TIMEOUT_MS) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { probe(context, uri) }
        }
        return verdict ?: Result.UNKNOWN
    }

    private fun probe(context: Context, uri: String): Result = try {
        val parsed = Uri.parse(uri)
        val opened = context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false
        if (opened) Result.AVAILABLE else Result.UNAVAILABLE
    } catch (e: java.io.FileNotFoundException) {
        Result.UNAVAILABLE
    } catch (e: SecurityException) {
        Result.UNAVAILABLE
    } catch (e: Exception) {
        // Anything else is not proof the file is gone; the player's own error handling will deal with it.
        Result.UNKNOWN
    }
}
