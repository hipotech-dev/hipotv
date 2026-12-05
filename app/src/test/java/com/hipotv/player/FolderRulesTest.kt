package com.hipotv.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderRulesTest {
    private val config = ScanConfig()

    @Test fun developmentFoldersAreSkippedEverywhere() {
        listOf(".git", "node_modules", ".gradle", ".idea", "__MACOSX").forEach {
            assertTrue(it, FolderRules.excludeDir(it, emptySet(), config))
        }
    }

    @Test fun buildFolderIsSkippedOnlyBesideAProject() {
        assertTrue(FolderRules.excludeDir("build", setOf("build.gradle.kts", "src"), config))
        assertTrue(FolderRules.excludeDir("dist", setOf("package.json"), config))
    }

    @Test fun personalFolderNamedBuildIsKept() {
        assertFalse(FolderRules.excludeDir("build", setOf("holiday.mp4", "wedding.mkv"), config))
        assertFalse(FolderRules.excludeDir("Movies", setOf("package.json"), config))
    }

    @Test fun userCanForceAFolderIn() {
        val forced = ScanConfig(forceInclude = setOf("node_modules", "build"))
        assertFalse(FolderRules.excludeDir("node_modules", emptySet(), forced))
        assertFalse(FolderRules.excludeDir("build", setOf("package.json"), forced))
    }

    @Test fun userCanAddExclusions() {
        val extra = ScanConfig(alwaysExcluded = ScanConfig.DEFAULT_ALWAYS + "backup")
        assertTrue(FolderRules.excludeDir("Backup", emptySet(), extra))
    }

    @Test fun appPrivateStorageIsSkipped() {
        assertTrue(FolderRules.isAppPrivate("Android/data/com.app/files"))
        assertTrue(FolderRules.isAppPrivate("android/obb"))
        assertFalse(FolderRules.isAppPrivate("Android/media/com.whatsapp"))
        assertFalse(FolderRules.isAppPrivate("Movies/Android"))
    }

    @Test fun flatListingsUseOnlyUnambiguousRules() {
        assertTrue(FolderRules.pathExcluded("Documents/app/node_modules/x", config))
        assertTrue(FolderRules.pathExcluded("Android/data/com.x", config))
        assertFalse(FolderRules.pathExcluded("Movies/build", config))
    }
}
