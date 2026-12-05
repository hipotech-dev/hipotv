package com.hipotv.player

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.core.content.ContextCompat
import java.io.File

data class StorageRoot(
    val title: String,
    val dir: File,
    val volume: String,
    val total: Long = 0,
    val free: Long = 0,
)

/** The file manager's access to storage: "All files access", or write permission before Android 11. */
object StorageAccess {

    fun granted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    /** Mounted drives with their real capacity. Reads the file system, so call it off the main thread. */
    fun roots(context: Context): List<StorageRoot> {
        @Suppress("DEPRECATION")
        val internal = Environment.getExternalStorageDirectory()
        val found = mutableListOf(StorageRoot("Internal storage", internal, Rules.INTERNAL))
        if (Build.VERSION.SDK_INT >= 30) {
            val manager = context.getSystemService(StorageManager::class.java)
            for (volume in manager.storageVolumes) {
                val dir = volume.directory
                if (!volume.isPrimary && dir != null && volume.state.startsWith(Environment.MEDIA_MOUNTED)) {
                    found.add(StorageRoot(volume.getDescription(context), dir, dir.name.lowercase()))
                }
            }
        } else {
            // Each drive offers an app folder; the drive itself is the part before "/Android/data/".
            context.getExternalFilesDirs(null).drop(1).filterNotNull().forEach {
                val dir = File(it.path.substringBefore("/Android/data/"))
                found.add(StorageRoot("USB or SD (${dir.name})", dir, dir.name.lowercase()))
            }
        }
        return found.map { it.copy(total = it.dir.totalSpace, free = it.dir.usableSpace) }
    }
}
