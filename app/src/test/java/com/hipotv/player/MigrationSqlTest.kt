package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the 2 to 3 and 3 to 4 migrations. Running it against a real v2 database needs a device (see report). */
class MigrationSqlTest {
    @Test fun migrationOnlyAddsColumns() {
        MIGRATION_2_3_SQL.forEach {
            assertTrue(it, it.startsWith("ALTER TABLE `videos` ADD COLUMN"))
            val upper = it.uppercase()
            assertFalse(it, listOf("DROP", "DELETE", "UPDATE", "RENAME").any { w -> upper.contains(w) })
            assertTrue("every new column needs a default so old rows stay valid: $it", upper.contains("DEFAULT"))
        }
    }

    @Test fun everyNewEntityColumnIsMigrated() {
        val migrated = MIGRATION_2_3_SQL.map { it.substringAfter("COLUMN `").substringBefore('`') }.toSet()
        assertEquals(setOf("validation", "mime", "container", "videoCodec", "width", "height", "verifiedAt", "modifiedAt"), migrated)
        val fields = Video::class.java.declaredFields.map { it.name }.toSet()
        assertTrue(fields.containsAll(migrated))
    }

    @Test fun legacyRowsReadAsUnverifiedAndAreStillShown() {
        val old = Video("id", "n.mp4", "u", "primary", "f", 1, 0, 0)
        assertEquals(Validation.UNVERIFIED, old.status())
        assertTrue(Library.active(listOf(old)).isNotEmpty())
        assertTrue(old.favorite.not() && old.position == 0L)
    }

    // ---- 3 to 4: an index on playlist_videos.videoId ----

    @Test fun migrationThreeToFourOnlyCreatesAnIndex() {
        assertEquals(1, MIGRATION_3_4_SQL.size)
        MIGRATION_3_4_SQL.forEach {
            val upper = it.uppercase()
            assertTrue(it, upper.startsWith("CREATE INDEX IF NOT EXISTS"))
            assertFalse(it, listOf("DROP", "DELETE", "UPDATE", "RENAME", "ALTER", "INSERT").any { w -> upper.contains(w) })
        }
    }

    @Test fun indexNameIsTheOneRoomDerivesFromTheEntity() {
        // Room validates the schema after migrating: a different name would fail to open the database.
        val sql = MIGRATION_3_4_SQL.single()
        assertTrue(sql, sql.contains("`index_playlist_videos_videoId`"))
        assertTrue(sql, sql.contains("ON `playlist_videos` (`videoId`)"))
    }

    @Test fun indexedColumnExistsOnTheEntity() {
        assertTrue(PlaylistVideo::class.java.declaredFields.any { it.name == "videoId" })
    }
}
