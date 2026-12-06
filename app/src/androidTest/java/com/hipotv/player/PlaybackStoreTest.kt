package com.hipotv.player

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The saved queue and position in a real (in-memory) Room database. WRITTEN, NOT RUN: it needs a device or emulator.
 * It covers what the JVM tests cannot: the generated SQL, the transactions, and a position that points into a
 * queue that was replaced (test I: restart restores the right queue).
 */
@RunWith(AndroidJUnit4::class)
class PlaybackStoreTest {
    private lateinit var db: AppDatabase
    private val dao get() = db.playback()

    @Before fun open() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    @Test fun nothingSavedMeansNoQueue() = runBlocking {
        assertNull(dao.savedQueue())
    }

    @Test fun queueAndPositionRoundTripInOrder() = runBlocking {
        dao.replaceQueue(listOf("a", "b", "c"))
        dao.upsertState(PlaybackStateRow(1, "b", 1, 42_000, 1))
        assertEquals(SavedQueue(listOf("a", "b", "c"), 1, 42_000), dao.savedQueue())
    }

    @Test fun aPositionUpdateDoesNotTouchTheQueue() = runBlocking {
        dao.replaceQueue(listOf("a", "b"))
        dao.upsertState(PlaybackStateRow(1, "a", 0, 1_000, 1))
        dao.upsertState(PlaybackStateRow(1, "a", 0, 9_000, 2))
        assertEquals(SavedQueue(listOf("a", "b"), 0, 9_000), dao.savedQueue())
    }

    @Test fun aReplacedQueueWithAnOldStateRowIsRealignedByMediaId() = runBlocking {
        dao.replaceQueue(listOf("a", "b", "c"))
        dao.upsertState(PlaybackStateRow(1, "c", 2, 5_000, 1))
        // The queue changed (a removed) but the process died before the new state row was written.
        dao.replaceQueue(listOf("b", "c"))
        assertEquals(SavedQueue(listOf("b", "c"), 1, 5_000), dao.savedQueue())
    }

    @Test fun aQueueWithoutTheSavedVideoIsDroppedNotResumedWrongly() = runBlocking {
        dao.replaceQueue(listOf("a", "b"))
        dao.upsertState(PlaybackStateRow(1, "gone", 0, 5_000, 1))
        assertNull(dao.savedQueue())
    }

    @Test fun exitForgetsEverything() = runBlocking {
        dao.replaceQueue(listOf("a", "b"))
        dao.upsertState(PlaybackStateRow(1, "a", 0, 1, 1))
        dao.forget()
        assertNull(dao.savedQueue())
        assertEquals(emptyList<String>(), dao.queueIds())
    }

    @Test fun aLibrarySizedQueueIsStored() = runBlocking {
        val ids = (0 until 5_000).map { "primary:Movies/video-$it.mp4" }
        dao.replaceQueue(ids)
        dao.upsertState(PlaybackStateRow(1, ids[4_321], 4_321, 7, 1))
        assertEquals(4_321, dao.savedQueue()!!.index)
        assertEquals(5_000, dao.savedQueue()!!.ids.size)
    }
}
