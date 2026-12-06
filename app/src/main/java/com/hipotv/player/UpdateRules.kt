package com.hipotv.player

import java.io.File
import java.net.URI
import java.security.MessageDigest

/*
 * Pure rules of the in-app updater. Nothing here touches Android, so unit tests can prove every decision
 * the updater makes before it opens the system installer: which release is newer, whether the release
 * metadata can be trusted, when to bother the user, and whether a downloaded file may be installed.
 */

/** Name of the manifest asset that CI attaches to every release (see UPDATES.md). */
internal const val MANIFEST_ASSET = "HipoTV-update.json"

/** Everything that can go wrong, each with a sentence an ordinary user can act on. */
internal enum class UpdateError(val userMessage: String) {
    OFFLINE("Can't reach the update server. Check the internet connection and try again."),
    SERVER("The update server is not answering right now. Try again later."),
    RATE_LIMITED("Update checks were made too often. Try again in a little while."),
    INVALID_METADATA("The latest release information is not valid, so it was ignored."),
    NO_APK("The latest release has no installable HipoTV file."),
    UNSUPPORTED_ANDROID("The newest HipoTV needs a newer version of Android than this device has."),
    STORAGE("There is not enough free storage to download the update. Free some space and try again."),
    DOWNLOAD("The download was interrupted. Check the connection and try again."),
    CHECKSUM("The downloaded file is damaged or was changed, so it was deleted. Try again."),
    INVALID_APK("The downloaded file is not a valid HipoTV update, so it was deleted."),
    SIGNATURE("The update is not signed by the same publisher as this app, so it will not be installed."),
    DOWNGRADE("The downloaded file is not newer than the installed version, so it will not be installed."),
    NO_INSTALLER("This device has no app installer that HipoTV can open."),
    CANCELLED("Installation was cancelled. The update is still ready whenever you want it."),
    INSTALL_FAILED("Android could not install the update. Try again."),
}

internal data class ReleaseAsset(val name: String, val url: String, val size: Long, val digest: String?)

internal data class ReleaseInfo(
    val tag: String,
    val title: String,
    val body: String,
    val publishedAt: String?,
    val draft: Boolean,
    val prerelease: Boolean,
    val assets: List<ReleaseAsset>,
)

/** The facts CI read out of the built APK itself and published beside it. */
internal data class UpdateManifest(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val minSdk: Int,
    val apkName: String,
    val apkSize: Long,
    val sha256: String,
)

/** A release the updater has fully validated and is willing to offer. */
internal data class AvailableUpdate(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val publishedAt: String?,
    val apkUrl: String,
    val apkName: String,
    val apkSize: Long,
    val sha256: String,
)

internal sealed interface Resolution {
    data class Ok(val update: AvailableUpdate) : Resolution
    data class Rejected(val error: UpdateError, val detail: String) : Resolution
}

internal enum class UpdateVerdict { UP_TO_DATE, UPDATE_AVAILABLE, INSTALLED_IS_NEWER }

/** What the installed app and a downloaded archive each say about themselves. */
internal data class PackageFacts(val packageName: String?, val versionCode: Long, val signerSha256: Set<String>)

internal object UpdateRules {
    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val APK_NAME = Regex("^[A-Za-z0-9._-]{1,120}\\.apk$")

    /** versionCode is the only thing that decides whether an update is newer. Names are for people. */
    fun verdict(installedCode: Long, latestCode: Long): UpdateVerdict = when {
        latestCode > installedCode -> UpdateVerdict.UPDATE_AVAILABLE
        latestCode == installedCode -> UpdateVerdict.UP_TO_DATE
        else -> UpdateVerdict.INSTALLED_IS_NEWER
    }

    fun isSha256(text: String?) = text != null && SHA256.matches(text)

    /** The first download address must be this repository's own release asset, over HTTPS. */
    fun isTrustedAssetUrl(url: String, repo: String): Boolean {
        val uri = parse(url) ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals("github.com", true) &&
            uri.path.orEmpty().startsWith("/$repo/releases/download/", ignoreCase = true)
    }

    /** GitHub sends release downloads to its own storage hosts. Anything else, or plain HTTP, is refused. */
    fun isTrustedRedirect(url: String): Boolean {
        val uri = parse(url) ?: return false
        val host = uri.host?.lowercase() ?: return false
        return uri.scheme.equals("https", true) &&
            (host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com"))
    }

    private fun parse(url: String): URI? = try { URI(url) } catch (e: Exception) { null }

    /**
     * Joins the release and its manifest into one offer, or says exactly why not. Everything the app will
     * later rely on (file name, address, size, checksum, package) is checked here, once.
     */
    fun resolve(release: ReleaseInfo, manifest: UpdateManifest, repo: String, appId: String, deviceSdk: Int): Resolution {
        fun no(error: UpdateError, why: String) = Resolution.Rejected(error, why)
        if (release.draft) return no(UpdateError.INVALID_METADATA, "release is a draft")
        if (release.prerelease) return no(UpdateError.INVALID_METADATA, "release is a prerelease")
        if (manifest.packageName != appId) return no(UpdateError.INVALID_METADATA, "manifest is for ${manifest.packageName}")
        if (manifest.versionCode <= 0) return no(UpdateError.INVALID_METADATA, "versionCode ${manifest.versionCode}")
        if (manifest.versionName.isBlank()) return no(UpdateError.INVALID_METADATA, "blank versionName")
        if (!isSha256(manifest.sha256)) return no(UpdateError.INVALID_METADATA, "bad sha256")
        if (manifest.apkSize <= 0) return no(UpdateError.INVALID_METADATA, "bad size")
        if (!APK_NAME.matches(manifest.apkName)) return no(UpdateError.INVALID_METADATA, "bad apk name")
        val asset = release.assets.firstOrNull { it.name == manifest.apkName }
            ?: return no(UpdateError.NO_APK, "asset ${manifest.apkName} missing")
        if (!isTrustedAssetUrl(asset.url, repo)) return no(UpdateError.INVALID_METADATA, "untrusted asset url")
        if (asset.size > 0 && asset.size != manifest.apkSize) return no(UpdateError.INVALID_METADATA, "size mismatch")
        val digest = asset.digest?.lowercase()?.removePrefix("sha256:")
        // GitHub computes its own digest when the file is uploaded; if it is there it must agree with the manifest.
        if (asset.digest != null && digest != manifest.sha256) return no(UpdateError.INVALID_METADATA, "digest mismatch")
        if (manifest.minSdk > deviceSdk) return no(UpdateError.UNSUPPORTED_ANDROID, "needs sdk ${manifest.minSdk}")
        return Resolution.Ok(
            AvailableUpdate(
                versionCode = manifest.versionCode,
                versionName = manifest.versionName,
                notes = release.body,
                publishedAt = release.publishedAt,
                apkUrl = asset.url,
                apkName = asset.name,
                apkSize = manifest.apkSize,
                sha256 = manifest.sha256,
            ),
        )
    }

    /**
     * The last gate before Android's installer opens. Null means the archive may be installed.
     * Signing certificates must match exactly: Android would refuse a different one anyway, and a
     * different one means the file did not come from the HipoTV publisher.
     */
    fun checkArchive(installed: PackageFacts, archive: PackageFacts?, update: AvailableUpdate): UpdateError? = when {
        archive == null || archive.packageName == null -> UpdateError.INVALID_APK
        archive.packageName != installed.packageName -> UpdateError.INVALID_APK
        archive.versionCode != update.versionCode -> UpdateError.INVALID_APK
        archive.versionCode <= installed.versionCode -> UpdateError.DOWNGRADE
        archive.signerSha256.isEmpty() || archive.signerSha256 != installed.signerSha256 -> UpdateError.SIGNATURE
        else -> null
    }

    fun checksumMatches(actual: String, expected: String) =
        MessageDigest.isEqual(actual.lowercase().toByteArray(), expected.lowercase().toByteArray())

    // ---- When to talk to the user ----

    const val DAY_MS = 24L * 60 * 60 * 1000

    /** Choices for how long "Remind me later" stays quiet. */
    val remindDays = listOf(1, 3, 7)

    /** An automatic check at launch is skipped when one ran recently. Manual checks are never skipped. */
    const val LAUNCH_CHECK_GAP_MS = 6L * 60 * 60 * 1000

    /** Opening the update section of Settings refreshes at most this often. */
    const val SETTINGS_CHECK_GAP_MS = 15L * 60 * 1000

    fun shouldCheck(nowMs: Long, lastAttemptMs: Long, gapMs: Long, blockedUntilMs: Long): Boolean {
        if (blockedUntilMs > nowMs) return false
        // A clock set backwards must not stop checking for ever.
        return lastAttemptMs <= 0 || lastAttemptMs > nowMs || nowMs - lastAttemptMs >= gapMs
    }

    fun remindAtMs(nowMs: Long, daysIndex: Int) = nowMs + remindDays[daysIndex.coerceIn(0, remindDays.lastIndex)] * DAY_MS

    /**
     * Whether to open the update dialog by itself. A newer release than the one the user postponed always
     * asks again. Nothing opens by itself while a video is playing: the update waits in Settings instead.
     */
    fun shouldPrompt(
        nowMs: Long,
        installedCode: Long,
        updateCode: Long,
        snoozedCode: Long,
        snoozeUntilMs: Long,
        playing: Boolean,
    ): Boolean {
        if (verdict(installedCode, updateCode) != UpdateVerdict.UPDATE_AVAILABLE) return false
        if (playing) return false
        val longestSnooze = remindDays.max() * DAY_MS
        val snoozed = snoozedCode == updateCode && snoozeUntilMs > nowMs && snoozeUntilMs - nowMs <= longestSnooze
        return !snoozed
    }

    /** Space needed for a download that may already be partly on disk, with a margin for the installer's own copy. */
    fun requiredFreeBytes(totalBytes: Long, alreadyHave: Long): Long =
        (totalBytes - alreadyHave).coerceAtLeast(0) + totalBytes / 10 + 16L * 1024 * 1024
}

/** Streaming SHA-256 so a 100 MB file never has to fit in memory. */
internal object Hashing {
    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return hex(digest.digest())
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append("0123456789abcdef"[(b.toInt() shr 4) and 0xF])
            append("0123456789abcdef"[b.toInt() and 0xF])
        }
    }
}

/** Plain-text formatting helpers for the update screens. */
internal object UpdateFormat {
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** "2026-12-06T10:00:00Z" becomes "6 Dec 2026". Null when the text is not a date. */
    fun date(iso: String?): String? {
        val m = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(iso.orEmpty()) ?: return null
        val (y, mo, d) = m.destructured
        val month = months.getOrNull(mo.toInt() - 1) ?: return null
        return "${d.toInt()} $month $y"
    }

    fun size(bytes: Long): String = when {
        bytes <= 0 -> ""
        bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    /** "Never", "Just now", "5 minutes ago", "3 hours ago", then the date. */
    fun checked(nowMs: Long, lastMs: Long): String {
        if (lastMs <= 0) return "Never"
        val minutes = (nowMs - lastMs) / 60_000
        return when {
            minutes < 0 -> day(lastMs)
            minutes < 1 -> "Just now"
            minutes < 60 -> "$minutes minute${if (minutes == 1L) "" else "s"} ago"
            minutes < 24 * 60 -> "${minutes / 60} hour${if (minutes / 60 == 1L) "" else "s"} ago"
            else -> day(lastMs)
        }
    }

    // java.time needs Android 8; this app supports Android 6.
    private fun day(ms: Long): String {
        val c = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }
        return "${c.get(java.util.Calendar.DAY_OF_MONTH)} ${months[c.get(java.util.Calendar.MONTH)]} ${c.get(java.util.Calendar.YEAR)}"
    }

    fun percent(done: Long, total: Long): Int = if (total <= 0) 0 else ((done * 100) / total).toInt().coerceIn(0, 100)
}

internal data class NoteSection(val title: String, val items: List<String>)

/**
 * Turns the Markdown of a GitHub release into short sections for the What's New panel. Raw Markdown, links,
 * contributor credits and the "Full Changelog" line are never shown to the user.
 */
internal object ReleaseNotes {
    private const val DEFAULT = "What's new"
    private const val MAX_SECTIONS = 6
    private const val MAX_ITEMS = 12
    private const val MAX_LENGTH = 160
    private val heading = Regex("^\\s*#{1,6}\\s+(.*?)\\s*#*\\s*$")
    private val bullet = Regex("^\\s*[-*+]\\s+(.*)$")
    private val credit = Regex("\\s+by\\s+@\\S+(\\s+in\\s+\\S+)?\\s*$")
    private val link = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val bareUrl = Regex("https?://\\S+")

    fun parse(body: String): List<NoteSection> {
        val sections = LinkedHashMap<String, MutableList<String>>()
        var title: String? = DEFAULT
        for (raw in body.replace("\r\n", "\n").lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("<!--") || line.startsWith("---")) continue
            if (line.contains("Full Changelog", ignoreCase = true)) continue
            val head = heading.matchEntire(raw)
            if (head != null) {
                title = categorize(head.groupValues[1])
                continue
            }
            val current = title ?: continue
            val text = clean(bullet.matchEntire(raw)?.groupValues?.get(1) ?: line)
            if (text.isEmpty()) continue
            val items = sections.getOrPut(current) { mutableListOf() }
            if (items.size < MAX_ITEMS && text !in items) items += text
        }
        return sections.entries.take(MAX_SECTIONS).map { NoteSection(it.key, it.value) }
    }

    /** Maps whatever the author wrote as a heading to one of HipoTV's four groups. Null drops the section. */
    fun categorize(heading: String): String? {
        val h = heading.lowercase().replace("*", "").trim()
        return when {
            h.isEmpty() -> DEFAULT
            "contributor" in h -> null
            "fix" in h || "bug" in h -> "Bug fixes"
            "perf" in h || "faster" in h || "speed" in h -> "Performance"
            "improv" in h || "enhanc" in h -> "Improvements"
            "feature" in h || "added" in h || h == "new" -> "New features"
            "what's" in h || "whats" in h || "change" in h || "release" in h -> DEFAULT
            else -> heading.replace("*", "").trim().take(40)
        }
    }

    private fun clean(text: String): String {
        var t = text
        t = link.replace(t) { it.groupValues[1] }
        t = credit.replace(t, "")
        t = bareUrl.replace(t, "")
        t = t.replace("**", "").replace("__", "").replace("`", "").replace(Regex("\\s{2,}"), " ").trim()
        t = t.trimEnd('-', ':', ' ')
        return if (t.length > MAX_LENGTH) t.take(MAX_LENGTH - 1).trimEnd() + "…" else t
    }
}
