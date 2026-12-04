package com.hipotv.player

import android.app.Activity
import android.content.ContentValues
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/**
 * Rename and delete through supported Android APIs only.
 * Files from authorized folders use the Storage Access Framework. Indexed (MediaStore) files
 * need the system consent dialog, which this app uses on Android 11 and newer.
 */
class FileOps(
    private val activity: Activity,
    private val model: MainViewModel,
    private val notify: (String) -> Unit,
    private val askConsent: (IntentSender, () -> Unit) -> Unit,
) {
    private val resolver = activity.contentResolver

    fun delete(video: Video) {
        val uri = Uri.parse(video.uri)
        if (uri.scheme == "file") {
            model.fileOperation("Deleted ${video.name}") {
                FileSystem.delete(File(checkNotNull(uri.path)))
                model.forget(video.id)
            }
        } else if (DocumentsContract.isDocumentUri(activity, uri)) {
            model.fileOperation("Deleted ${video.name}") {
                check(DocumentsContract.deleteDocument(resolver, uri)) { "The file was not deleted" }
                model.forget(video.id)
            }
        } else if (Build.VERSION.SDK_INT >= 30) {
            // The system dialog performs the deletion once the user agrees.
            request(MediaStore.createDeleteRequest(resolver, listOf(uri)).intentSender) {
                model.fileOperation("Deleted ${video.name}") { model.forget(video.id) }
            }
        } else {
            notify("Deleting this file needs Android 11 or newer.")
        }
    }

    fun rename(video: Video, newName: String) {
        val uri = Uri.parse(video.uri)
        val path = if (video.folder.isEmpty()) newName else "${video.folder}/$newName"
        val renamed = video.copy(id = Rules.videoId(video.volume, path), name = newName)
        if (uri.scheme == "file") {
            model.fileOperation("Renamed to $newName") {
                val file = FileSystem.rename(File(checkNotNull(uri.path)), newName)
                model.applyRename(video.id, renamed.copy(uri = Uri.fromFile(file).toString()))
            }
        } else if (DocumentsContract.isDocumentUri(activity, uri)) {
            model.fileOperation("Renamed to $newName") {
                val newUri = checkNotNull(DocumentsContract.renameDocument(resolver, uri, newName)) {
                    "The file was not renamed"
                }
                model.applyRename(video.id, renamed.copy(uri = newUri.toString()))
            }
        } else if (Build.VERSION.SDK_INT >= 30) {
            request(MediaStore.createWriteRequest(resolver, listOf(uri)).intentSender) {
                model.fileOperation("Renamed to $newName") {
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
                    check(resolver.update(uri, values, null, null) > 0) { "The file was not renamed" }
                    model.applyRename(video.id, renamed)
                }
            }
        } else {
            notify("Renaming this file needs Android 11 or newer.")
        }
    }

    private fun request(sender: IntentSender, action: () -> Unit) {
        try {
            askConsent(sender, action)
        } catch (e: android.content.ActivityNotFoundException) {
            notify("This TV cannot show the system permission dialog.")
        }
    }
}
