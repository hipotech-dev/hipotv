package com.hipotv.player

import android.content.Context

/**
 * Which folders the scanner skips. Defaults are conservative; users can add names or force a name
 * to be scanned, so a personal folder called "build" is never lost.
 */
data class ScanConfig(
    /** Skipped wherever they appear: version control, package caches, OS junk. */
    val alwaysExcluded: Set<String> = DEFAULT_ALWAYS,
    /** Skipped only beside a project file, so a holiday folder called "build" is kept. */
    val projectOutput: Set<String> = DEFAULT_PROJECT_OUTPUT,
    /** Names the user wants scanned whatever the rules say. */
    val forceInclude: Set<String> = emptySet(),
) {
    companion object {
        val DEFAULT_ALWAYS = setOf(
            ".git", ".svn", ".hg", "node_modules", ".gradle", ".idea", "__macosx",
            ".thumbnails", ".trash", ".recycle", "\$recycle.bin", "system volume information", "lost+found",
        )
        val DEFAULT_PROJECT_OUTPUT = setOf("build", "dist", "out", "target", ".next", ".cache")
        val PROJECT_MARKERS = setOf(
            "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "package.json",
            "pom.xml", "cargo.toml", "cmakelists.txt", "makefile", "pubspec.yaml", "tsconfig.json", ".git",
        )

        private const val PREFS = "scan_config"

        fun load(context: Context): ScanConfig {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            fun set(key: String) = p.getStringSet(key, emptySet()).orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            return ScanConfig(
                alwaysExcluded = DEFAULT_ALWAYS + set("extra_excluded"),
                forceInclude = set("force_include"),
            )
        }
    }
}

object FolderRules {
    /** Whether a directory is skipped. [siblings] are the lowercase names beside it, used for project detection. */
    fun excludeDir(name: String, siblings: Set<String>, config: ScanConfig): Boolean {
        val n = name.trim().lowercase()
        if (n in config.forceInclude) return false
        if (n in config.alwaysExcluded) return true
        if (n in config.projectOutput) return siblings.any { it in ScanConfig.PROJECT_MARKERS }
        return false
    }

    /** Android app-private storage: unreadable, and never a user's library. Path is relative to the volume root. */
    fun isAppPrivate(path: String): Boolean {
        val parts = path.trim('/').split('/')
        return parts.size >= 2 && parts[0].equals("android", true) &&
            (parts[1].equals("data", true) || parts[1].equals("obb", true))
    }

    /** For flat listings such as MediaStore, where siblings are unknown: only the unambiguous rules apply. */
    fun pathExcluded(path: String, config: ScanConfig): Boolean {
        if (isAppPrivate(path)) return true
        return path.trim('/').split('/').any { seg ->
            val n = seg.trim().lowercase()
            n in config.alwaysExcluded && n !in config.forceInclude
        }
    }
}
