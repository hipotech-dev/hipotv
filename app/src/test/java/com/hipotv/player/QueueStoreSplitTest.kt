package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueStoreSplitTest {
    private val ids = listOf("primary|Movies/a b.mp4", "usb-1|TV/ü ñ.mkv", "primary|x=1&y=2.mp4")

    @Test fun legacyFormRoundTrips() {
        val saved = SavedQueue(ids, 1, 4_200)
        assertEquals(saved, QueueStore.decode(QueueStore.encode(saved)))
    }

    @Test fun splitFormRoundTrips() {
        val decoded = QueueStore.decodeSplit(QueueStore.encodeIds(ids), QueueStore.encodeState(2, 99))
        assertEquals(SavedQueue(ids, 2, 99), decoded)
    }

    @Test fun splitAndLegacyFormsDescribeTheSameQueue() {
        val saved = SavedQueue(ids, 0, 7)
        assertEquals(
            QueueStore.decode(QueueStore.encode(saved)),
            QueueStore.decodeSplit(QueueStore.encodeIds(saved.ids), QueueStore.encodeState(saved.index, saved.positionMs)),
        )
    }

    @Test fun aPositionUpdateDoesNotTouchTheIds() {
        val idsText = QueueStore.encodeIds(ids)
        val a = QueueStore.decodeSplit(idsText, QueueStore.encodeState(0, 1_000))!!
        val b = QueueStore.decodeSplit(idsText, QueueStore.encodeState(2, 9_000))!!
        assertEquals(a.ids, b.ids)
        assertEquals(2, b.index)
        assertEquals(9_000L, b.positionMs)
    }

    @Test fun anIdWithANewlineCannotBreakTheLayout() {
        val tricky = listOf("a\nb", "c")
        assertEquals(tricky, QueueStore.decodeSplit(QueueStore.encodeIds(tricky), QueueStore.encodeState(0, 0))!!.ids)
    }

    @Test fun damagedSplitFormIsRejectedNotThrown() {
        val good = QueueStore.encodeIds(ids)
        assertNull(QueueStore.decodeSplit(null, "0\n0"))
        assertNull(QueueStore.decodeSplit(good, null))
        assertNull(QueueStore.decodeSplit("", "0\n0"))
        assertNull(QueueStore.decodeSplit(good, "x\n0"))
        assertNull(QueueStore.decodeSplit(good, "0\nx"))
        assertNull(QueueStore.decodeSplit(good, "0"))
        assertNull(QueueStore.decodeSplit(good, "0\n-5"))
        assertNull("index past the end", QueueStore.decodeSplit(good, "3\n0"))
        assertNull("negative index", QueueStore.decodeSplit(good, "-1\n0"))
        assertNull("bad escape", QueueStore.decodeSplit("%zz", "0\n0"))
    }

    @Test fun legacyDamageIsStillRejected() {
        assertNull(QueueStore.decode(null))
        assertNull(QueueStore.decode("0\n0"))
        assertNull(QueueStore.decode("9\n0\na"))
    }

    @Test fun aWholeLibraryQueueRoundTrips() {
        val big = (1..10_000).map { "primary|Movies/Season/episode %05d.mkv".format(it) }
        val back = QueueStore.decodeSplit(QueueStore.encodeIds(big), QueueStore.encodeState(9_999, 1))!!
        assertEquals(big, back.ids)
    }
}
