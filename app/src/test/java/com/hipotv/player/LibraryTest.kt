package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTest {
    private fun video(name: String, volume: String = Rules.INTERNAL, duration: Long = 60_000) =
        Video(name, name, "content://$name", volume, "Movies", 1, duration, 1)

    @Test fun groupsByStorageAndFormat() {
        val lists = Library.playlists(listOf(video("a.mp4"), video("b.mkv", "abcd-1234")))
            .associateBy { it.title }
        assertEquals(1, lists.getValue("Internal Storage Videos").videos.size)
        assertEquals(1, lists.getValue("External Storage Videos").videos.size)
        assertEquals(1, lists.getValue("Format: MKV").videos.size)
        assertTrue("Favorites" !in lists)
    }

    @Test fun unknownDurationIsNotShort() {
        val lists = Library.playlists(listOf(video("a.mp4", duration = 0)))
        assertTrue(lists.none { it.title == "Short Videos" })
    }

    @Test fun searchMatchesNameFolderAndExtension() {
        val all = listOf(video("Holiday.mp4"), video("b.mkv"))
        assertEquals(1, Library.search(all, "holi").size)
        assertEquals(1, Library.search(all, ".mkv").size)
        assertEquals(2, Library.search(all, "movies").size)
        assertTrue(Library.search(all, " ").isEmpty())
    }
}
