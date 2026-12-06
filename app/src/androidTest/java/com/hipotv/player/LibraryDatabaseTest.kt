package com.hipotv.player

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Room, in memory. Covers what JVM tests cannot: the SQL of the new queries, the transaction in
 * relinkVideo, and chunked lookups above SQLite's variable limit. Needs a device or emulator.
 */
@RunWith(AndroidJUnit4::class)
class LibraryDatabaseTest {
    private lateinit var db: AppDatabase
    private val dao get() = db.videos()

    @Before fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun video(path: String, volume: String = "primary", validation: Int = Validation.VALID.code) = Video(
        id = Rules.videoId(volume, path), name = path.substringAfterLast('/'), uri = "file:///$path", volume = volume,
        folder = path.substringBeforeLast('/', ""), size = 100, duration = 60_000, dateAdded = 5,
        validation = validation, modifiedAt = 1_000,
    )

    @Test fun relinkCarriesUserDataAndPlaylistsToTheNewRow() = runBlocking {
        val old = video("Movies/a.mp4").copy(favorite = true, position = 12_000, lastPlayed = 77, watched = true, dateAdded = 3)
        val new = video("Archive/a.mp4")
        dao.upsert(listOf(old, new))
        val playlist = dao.insertPlaylist(Playlist(name = "Weekend"))
        dao.addToPlaylist(playlist, old.id)

        dao.relinkVideo(old.id, new.id)

        assertNull("the old row is gone", dao.get(old.id))
        val moved = dao.get(new.id)!!
        assertTrue(moved.favorite && moved.watched)
        assertEquals(12_000L, moved.position)
        assertEquals(77L, moved.lastPlayed)
        assertEquals(3L, moved.dateAdded)
        val entries = dao.observeEntries().first()
        assertEquals(listOf(new.id), entries.map { it.videoId })
    }

    @Test fun relinkWithAMissingRowChangesNothing() = runBlocking {
        val only = video("Movies/a.mp4").copy(favorite = true)
        dao.upsert(listOf(only))
        dao.relinkVideo(only.id, "primary|nowhere.mp4")
        dao.relinkVideo("primary|nowhere.mp4", only.id)
        assertTrue(dao.get(only.id)!!.favorite)
        assertEquals(1, dao.all().size)
    }

    @Test fun relinkToTheSameIdIsHarmless() = runBlocking {
        val v = video("Movies/a.mp4").copy(favorite = true)
        dao.upsert(listOf(v))
        dao.relinkVideo(v.id, v.id)
        assertEquals(listOf(v.id), dao.all().map { it.id })
    }

    @Test fun getManyHandlesMoreIdsThanSqliteAllowsInOneStatement() = runBlocking {
        val rows = (1..2_500).map { video("Movies/v$it.mp4") }
        dao.upsert(rows)
        val found = dao.getMany(rows.map { it.id } + "primary|missing.mp4")
        assertEquals(2_500, found.size)
    }

    @Test fun underPathFindsAFileAndAFolderButNotSiblings() = runBlocking {
        dao.upsert(
            listOf(
                video("TV/Show_1/e1.mp4"), video("TV/Show_1/sub/e2.mp4"), video("TV/Show_12/e3.mp4"),
                video("TV/ShowX1/e4.mp4"), video("TV/Show_1.mp4"),
            ),
        )
        val folder = Rules.videoId("primary", "TV/Show_1")
        val found = dao.underPath(folder, Rules.likeEscape(folder) + "/%").map { it.id.substringAfter('|') }.toSet()
        assertEquals(setOf("TV/Show_1/e1.mp4", "TV/Show_1/sub/e2.mp4"), found)
    }

    @Test fun applyScannedKeepsUserDataOnRescan() = runBlocking {
        val first = video("Movies/a.mp4")
        dao.upsert(listOf(first.copy(favorite = true, position = 4_000)))
        dao.applyScanned(listOf(first.copy(size = 999)))
        val after = dao.get(first.id)!!
        assertTrue(after.favorite)
        assertEquals(4_000L, after.position)
        assertEquals(999L, after.size)
        assertFalse(dao.all().isEmpty())
    }
}
