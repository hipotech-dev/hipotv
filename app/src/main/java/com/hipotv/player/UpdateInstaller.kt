package com.hipotv.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

/** Two ways to hand the same verified file to Android's installer; the second is tried if the first has no handler. */
internal class InstallRequest(val primary: Intent, val fallback: Intent)

/**
 * The Android side of installing: reading what an APK says about itself, and opening the system installer.
 * HipoTV never installs silently. Android's own installer always asks the user to approve.
 */
internal object UpdateInstaller {
    private fun authority(context: Context) = context.packageName + ".updates"

    fun installedFacts(context: Context): PackageFacts {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        return factsOf(info)
    }

    /** Null when Android cannot parse the file as an APK. */
    fun archiveFacts(context: Context, file: File): PackageFacts? {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        var info: PackageInfo? = null
        try {
            info = pm.getPackageArchiveInfo(file.path, flags)
        } catch (e: Exception) {
            Log.w(UPDATE_TAG, "cannot read archive: $e")
        }
        return if (info == null) null else factsOf(info)
    }

    @Suppress("DEPRECATION")
    private fun factsOf(info: PackageInfo): PackageFacts {
        val signers = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        }
        val digests = signers.orEmpty().map { Hashing.sha256(it.toByteArray()) }.toSet()
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return PackageFacts(info.packageName, code, digests)
    }

    /** Android 8 and newer ask for permission per app ("Install unknown apps"). Older versions use one global switch. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    /** Opens the Android screen where the user can allow HipoTV to install updates. False if the device has none. */
    fun openInstallSettings(context: Context): Boolean {
        val screens = ArrayList<Intent>()
        if (Build.VERSION.SDK_INT >= 26) {
            screens += Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        }
        screens += Intent(Settings.ACTION_SECURITY_SETTINGS)
        screens += Intent(Settings.ACTION_SETTINGS)
        for (screen in screens) {
            if (context !is Activity) screen.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(screen)
                return true
            } catch (e: ActivityNotFoundException) {
                Log.w(UPDATE_TAG, "no settings screen for ${screen.action}")
            }
        }
        return false
    }

    /** Content-URI intents for [file]. The URI is readable by the installer only, for this one launch. */
    @Suppress("DEPRECATION")
    fun requestFor(context: Context, file: File): InstallRequest {
        val uri = FileProvider.getUriForFile(context, authority(context), file)
        val primary = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = uri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
        val fallback = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return InstallRequest(primary, fallback)
    }
}
