package com.hipotv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class FileSystemTest {
    @get:Rule val temp = TemporaryFolder()

    private val never = { false }

    private fun file(path: String, text: String = "data") =
        File(temp.root, path).apply {
            parentFile?.mkdirs()
            writeText(text)
        }

    private fun folder(path: String) = File(temp.root, path).apply { mkdirs() }

    @Test fun listsFoldersFirstAndHidesDotFiles() {
        file("b.mp4")
        file(".hidden")
        folder("z")
        val names = FileSystem.list(temp.root, FileSort.NAME, false)!!.map { it.name }
        assertEquals(listOf("z", "b.mp4"), names)
        assertEquals(3, FileSystem.list(temp.root, FileSort.NAME, true)!!.size)
        assertEquals(null, FileSystem.list(File(temp.root, "missing"), FileSort.NAME, false))
    }

    @Test fun rejectsUnsafeNames() {
        assertEquals(null, FileSystem.validName(".."))
        assertEquals(null, FileSystem.validName("a/b"))
        assertEquals(null, FileSystem.validName("  "))
        assertEquals("New folder", FileSystem.validName(" New folder "))
    }

    @Test fun createsAndRenamesWithoutOverwriting() {
        FileSystem.createFolder(temp.root, "Movies")
        assertThrows(IOException::class.java) { FileSystem.createFolder(temp.root, "Movies") }
        val a = file("a.mp4", "A")
        file("b.mp4", "B")
        assertThrows(IOException::class.java) { FileSystem.rename(a, "b.mp4") }
        assertEquals("c.mp4", FileSystem.rename(a, "c.mp4").name)
        assertEquals("B", File(temp.root, "b.mp4").readText())
    }

    @Test fun renamingLetterCaseNeverOverwritesAnotherFile() {
        val lower = file("a.mp4", "lower")
        file("A.mp4", "upper")
        // Only meaningful where both names can exist side by side.
        if (temp.root.list()!!.size == 2) {
            assertThrows(IOException::class.java) { FileSystem.rename(lower, "A.mp4") }
            assertEquals("upper", File(temp.root, "A.mp4").readText())
        }
    }

    @Test fun copyKeepsBothWhenTheNameIsTaken() {
        val source = file("film.mp4", "new")
        val destination = folder("usb")
        file("usb/film.mp4", "old")
        var bytes = 0L
        val copied = FileSystem.copy(source, destination, { bytes += it }, never)
        assertEquals("film (1).mp4", copied.name)
        assertEquals("new", copied.readText())
        assertEquals("old", File(destination, "film.mp4").readText())
        assertEquals(3L, bytes)
        assertTrue(source.exists())
    }

    @Test fun copiesFolderTrees() {
        file("season/one/e1.mkv", "1")
        file("season/e2.mkv", "22")
        val destination = folder("backup")
        FileSystem.copy(File(temp.root, "season"), destination, {}, never)
        assertEquals("1", File(destination, "season/one/e1.mkv").readText())
        assertEquals("22", File(destination, "season/e2.mkv").readText())
        assertEquals(3L, FileSystem.size(File(destination, "season")))
    }

    @Test fun refusesToCopyAFolderIntoItself() {
        file("a/x.mp4")
        val source = File(temp.root, "a")
        val inside = folder("a/b")
        assertThrows(IOException::class.java) { FileSystem.copy(source, inside, {}, never) }
        assertThrows(IOException::class.java) { FileSystem.move(source, inside, {}, never) }
        assertTrue(File(source, "x.mp4").exists())
    }

    @Test fun cancelledCopyLeavesNothingBehind() {
        file("a/1.mp4")
        val destination = folder("out")
        assertThrows(FileCancelled::class.java) {
            FileSystem.copy(File(temp.root, "a"), destination, {}, { true })
        }
        assertEquals(0, destination.listFiles()!!.size)
    }

    @Test fun cancelHalfwayRemovesThePartFile() {
        val source = file("big.mp4", "x".repeat(3 shl 20))
        val destination = folder("out")
        var written = 0L
        assertThrows(FileCancelled::class.java) {
            FileSystem.copy(source, destination, { written += it }, { written > 0 })
        }
        assertEquals(0, destination.listFiles()!!.size)
    }

    @Test fun moveRemovesTheOriginalAndKeepsBoth() {
        val source = file("film.mp4", "new")
        val destination = folder("d")
        file("d/film.mp4", "old")
        val moved = FileSystem.move(source, destination, {}, never)
        assertFalse(source.exists())
        assertEquals("film (1).mp4", moved.name)
        assertEquals(moved, FileSystem.move(moved, destination, {}, never))
    }

    @Test fun deleteDoesNotFollowLinks() {
        val keep = file("keep/precious.mp4")
        val doomed = folder("doomed")
        Files.createSymbolicLink(File(doomed, "link").toPath(), keep.parentFile!!.toPath())
        FileSystem.delete(doomed)
        assertFalse(doomed.exists())
        assertTrue(keep.exists())
    }

    @Test fun searchesSubfolders() {
        file("a/b/Holiday.mp4")
        file("a/notes.txt")
        val found = FileSystem.search(temp.root, "holi", false, 10, never)
        assertEquals(listOf("Holiday.mp4"), found.map { it.name })
    }

    @Test fun libraryPathsFollowRenames() {
        assertEquals("new/a.mp4", FileSystem.movedPath("old/a.mp4", "old", "new"))
        assertEquals("b.mp4", FileSystem.movedPath("a.mp4", "a.mp4", "b.mp4"))
        assertEquals(null, FileSystem.movedPath("older/a.mp4", "old", "new"))
        assertEquals("x/y.mp4", FileSystem.relativePath(File("/s/ABCD/x/y.mp4"), File("/s/ABCD")))
        assertEquals(null, FileSystem.relativePath(File("/s/ABCDE/y.mp4"), File("/s/ABCD")))
    }
}
