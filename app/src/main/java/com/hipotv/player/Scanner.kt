package com.hipotv.player

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

class Scanner(private val context: Context) {

    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_VIDEO
        else android.Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    suspend fun scan(): List<Video> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, Video>()
        if (hasPermission()) scanMediaStore(found)
        for (grant in context.contentResolver.persistedUriPermissions) {
            coroutineContext.ensureActive()
            try {
                val root = DocumentsContract.getTreeDocumentId(grant.uri)
                scanTree(grant.uri, root, found)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Typically a disconnected drive: its records stay, marked unavailable.
                Log.w("HipoScanner", "Cannot read folder ${grant.uri}", e)
            }
        }
        found.values.toList()
    }

    private suspend fun scanMediaStore(out: MutableMap<String, Video>) {
        val volumes: Collection<String> =
            if (Build.VERSION.SDK_INT >= 29) MediaStore.getExternalVolumeNames(context)
            else listOf("external")
        for (volume in volumes) {
            val collection = MediaStore.Video.Media.getContentUri(volume)
            @Suppress("DEPRECATION")
            val pathColumn =
                if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH
                else MediaStore.MediaColumns.DATA
            val columns = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.DATE_ADDED,
                pathColumn,
            )
            context.contentResolver.query(collection, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    coroutineContext.ensureActive()
                    val name = c.getString(1) ?: continue
                    val raw = c.getString(5).orEmpty()
                    val (volumeId, path) =
                        if (Build.VERSION.SDK_INT >= 29) {
                            val id = if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) Rules.INTERNAL else volume
                            id to (raw + name)
                        } else {
                            splitLegacyPath(raw)
                        }
                    val id = Rules.videoId(volumeId, path)
                    out[id] = Video(
                        id = id,
                        name = name,
                        uri = ContentUris.withAppendedId(collection, c.getLong(0)).toString(),
                        volume = volumeId.lowercase(),
                        folder = path.substringBeforeLast('/', ""),
                        size = c.getLong(2),
                        duration = c.getLong(3),
                        dateAdded = c.getLong(4) * 1000,
                    )
                }
            }
        }
    }

    private fun splitLegacyPath(file: String): Pair<String, String> {
        @Suppress("DEPRECATION")
        val internal = Environment.getExternalStorageDirectory().path + "/"
        if (file.startsWith(internal)) return Rules.INTERNAL to file.removePrefix(internal)
        val rest = file.removePrefix("/storage/")
        return rest.substringBefore('/') to rest.substringAfter('/')
    }

    private suspend fun scanTree(tree: android.net.Uri, rootId: String, out: MutableMap<String, Video>) {
        val pending = ArrayDeque(listOf(rootId))
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
        )
        while (pending.isNotEmpty()) {
            coroutineContext.ensureActive()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, pending.removeFirst())
            context.contentResolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == Document.MIME_TYPE_DIR) {
                        pending.add(docId)
                    } else if (Rules.isVideo(name)) {
                        val volume = docId.substringBefore(':').lowercase()
                        val path = docId.substringAfter(':')
                        val id = Rules.videoId(volume, path)
                        if (id !in out) {
                            out[id] = Video(
                                id = id,
                                name = name,
                                uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId).toString(),
                                volume = volume,
                                folder = path.substringBeforeLast('/', ""),
                                size = c.getLong(3),
                                duration = 0,
                                dateAdded = c.getLong(4),
                            )
                        }
                    }
                }
            }
        }
    }
}
