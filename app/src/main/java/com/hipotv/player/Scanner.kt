package com.hipotv.player

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Finds candidate videos on internal and removable storage and hands them to [ScanEngine], which
 * verifies new or changed files only. See [FolderRules] for what is skipped.
 */
class Scanner(
    private val context: Context,
    private val verifier: MediaVerifier = AndroidMediaVerifier(context),
) {

    val permission: String =
        if (Build.VERSION.SDK_INT >= 33) android.Manifest.permission.READ_MEDIA_VIDEO
        else android.Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    suspend fun scan(
        cache: Map<String, Video>,
        sink: LibrarySink,
        onProgress: (ScanProgress) -> Unit = {},
    ): ScanStats = withContext(Dispatchers.IO) {
        onProgress(ScanProgress(ScanPhase.PREPARING))
        val config = ScanConfig.load(context)
        ScanEngine(verifier).run(buildSources(config), cache, sink, onProgress)
    }

    private fun label(volume: String) = if (volume == Rules.INTERNAL) "internal storage" else "USB storage"

    private fun buildSources(config: ScanConfig): List<ScanSource> {
        val sources = mutableListOf<ScanSource>()
        if (hasPermission()) {
            if (Build.VERSION.SDK_INT >= 29) {
                for (name in MediaStore.getExternalVolumeNames(context)) {
                    val id = if (name == MediaStore.VOLUME_EXTERNAL_PRIMARY) Rules.INTERNAL else name.lowercase()
                    sources += ScanSource(label(id), setOf(id)) { mediaStoreEntries(name, config).asSequence() }
                }
            } else {
                val volumes = (StorageAccess.roots(context).map { it.volume } + Rules.INTERNAL).toSet()
                sources += ScanSource("storage", volumes) { mediaStoreEntries("external", config).asSequence() }
            }
        }
        for (grant in context.contentResolver.persistedUriPermissions) {
            try {
                val root = DocumentsContract.getTreeDocumentId(grant.uri)
                val volume = root.substringBefore(':').lowercase()
                sources += ScanSource("folder on ${label(volume)}", setOf(volume)) { treeEntries(grant.uri, root, volume, config) }
            } catch (e: Exception) {
                AppLog.w(TAG, "Ignoring unusable grant ${grant.uri}", e)
            }
        }
        return sources
    }

    private fun mediaStoreEntries(volume: String, config: ScanConfig): List<ScanEntry> {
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
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.MIME_TYPE,
        )
        val out = ArrayList<ScanEntry>()
        // Any failure here (drive pulled mid-query) propagates and marks the source failed.
        val cursor = context.contentResolver.query(collection, columns, null, null, null)
            ?: throw java.io.IOException("Media index unavailable for $volume")
        cursor.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!MediaFileValidator.isCandidate(name)) continue
                val raw = c.getString(5).orEmpty()
                val (volumeId, path) =
                    if (Build.VERSION.SDK_INT >= 29) {
                        val v = if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) Rules.INTERNAL else volume
                        v to (raw + name)
                    } else {
                        splitLegacyPath(raw)
                    }
                if (FolderRules.pathExcluded(path.substringBeforeLast('/', ""), config)) continue
                out += ScanEntry(
                    id = Rules.videoId(volumeId, path),
                    name = name,
                    uri = ContentUris.withAppendedId(collection, c.getLong(0)).toString(),
                    volume = volumeId.lowercase(),
                    folder = path.substringBeforeLast('/', ""),
                    size = c.getLong(2),
                    modified = c.getLong(6) * 1000,
                    dateAdded = c.getLong(4) * 1000,
                    mime = c.getString(7),
                    duration = c.getLong(3),
                )
            }
        }
        return out
    }

    private fun splitLegacyPath(file: String): Pair<String, String> {
        @Suppress("DEPRECATION")
        val internal = Environment.getExternalStorageDirectory().path + "/"
        if (file.startsWith(internal)) return Rules.INTERNAL to file.removePrefix(internal)
        val rest = file.removePrefix("/storage/")
        return rest.substringBefore('/') to rest.substringAfter('/')
    }

    private class Child(val docId: String, val name: String, val mime: String?, val size: Long, val modified: Long)

    private fun listChildren(tree: Uri, dirId: String): List<Child> {
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId)
        val cursor = context.contentResolver.query(uri, columns, null, null, null)
            ?: throw java.io.IOException("Cannot list $dirId")
        val out = ArrayList<Child>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                out += Child(c.getString(0), name, c.getString(2), c.getLong(3), c.getLong(4))
            }
        }
        return out
    }

    /**
     * Breadth-first walk of a granted folder. A directory is visited once, depth is capped, and an
     * unreadable subfolder is skipped, unless the root itself is gone, which means the drive left.
     */
    private fun treeEntries(tree: Uri, rootId: String, volume: String, config: ScanConfig): Sequence<ScanEntry> = sequence {
        val visited = HashSet<String>()
        val pending = ArrayDeque<Pair<String, Int>>()
        pending.add(rootId to 0)
        while (pending.isNotEmpty()) {
            val (dirId, depth) = pending.removeFirst()
            if (depth > MAX_DEPTH || !visited.add(dirId)) continue
            val children = try {
                listChildren(tree, dirId)
            } catch (e: Exception) {
                if (dirId == rootId) throw e
                listChildren(tree, rootId) // throws if the whole drive is gone
                AppLog.w(TAG, "Skipping unreadable folder $dirId", e)
                continue
            }
            val siblings = children.map { it.name.lowercase() }.toSet()
            for (child in children) {
                if (child.mime == Document.MIME_TYPE_DIR) {
                    val path = child.docId.substringAfter(':')
                    if (!FolderRules.isAppPrivate(path) && !FolderRules.excludeDir(child.name, siblings, config)) {
                        pending.add(child.docId to depth + 1)
                    }
                } else if (MediaFileValidator.isCandidate(child.name)) {
                    val path = child.docId.substringAfter(':')
                    yield(
                        ScanEntry(
                            id = Rules.videoId(volume, path),
                            name = child.name,
                            uri = DocumentsContract.buildDocumentUriUsingTree(tree, child.docId).toString(),
                            volume = volume,
                            folder = path.substringBeforeLast('/', ""),
                            size = child.size,
                            modified = child.modified,
                            dateAdded = child.modified,
                            mime = child.mime,
                        ),
                    )
                }
            }
        }
    }

    private companion object {
        const val TAG = "HipoScanner"
        const val MAX_DEPTH = 32
    }
}
