package com.hipotv.player

import java.io.File
import java.io.IOException

enum class FileSort(val title: String) { NAME("Name"), DATE("Date"), SIZE("Size"), TYPE("Type") }

class FileCancelled : IOException("Cancelled")

/** File operations on plain paths, free of Android types so they can be unit tested. */
object FileSystem {

    /** java.nio.file needs Android 8, so a link is found by where its path really leads. */
    private fun isLink(file: File): Boolean {
        val parent = file.absoluteFile.parentFile?.canonicalFile ?: return false
        val here = File(parent, file.name)
        return here.canonicalFile != here
    }

    /** Folder contents with folders first. Null when the folder cannot be read. */
    fun list(folder: File, sort: FileSort, showHidden: Boolean): List<File>? {
        val files = folder.listFiles() ?: return null
        return sorted(files.filter { showHidden || !it.name.startsWith('.') }, sort)
    }

    fun sorted(files: List<File>, sort: FileSort): List<File> {
        val byName = compareBy<File> { it.name.lowercase() }
        val order = when (sort) {
            FileSort.NAME -> byName
            FileSort.DATE -> compareByDescending<File> { it.lastModified() }.then(byName)
            FileSort.SIZE -> compareByDescending<File> { if (it.isDirectory) 0L else it.length() }.then(byName)
            FileSort.TYPE -> compareBy<File> { it.extension.lowercase() }.then(byName)
        }
        return files.sortedWith(compareBy<File> { !it.isDirectory }.then(order))
    }

    fun validName(input: String): String? {
        val name = input.trim()
        val bad = name.isEmpty() || name == "." || name == ".." || name.any { it in "/\\:*?\"<>|" }
        return if (bad) null else name
    }

    fun createFolder(parent: File, input: String): File {
        val name = validName(input) ?: throw IOException("That name is not allowed")
        val folder = File(parent, name)
        if (folder.exists()) throw IOException("\"$name\" already exists")
        if (!folder.mkdir()) throw IOException("Cannot create a folder here")
        return folder
    }

    fun rename(file: File, input: String): File {
        val name = validName(input) ?: throw IOException("That name is not allowed")
        val target = File(file.parentFile, name)
        if (name == file.name) return file
        // On USB file systems a change of letter case already "exists", but is not listed as an entry.
        val taken = file.absoluteFile.parentFile?.list()?.contains(name) == true ||
            (target.exists() && !name.equals(file.name, ignoreCase = true))
        if (taken) throw IOException("\"$name\" already exists")
        if (!file.renameTo(target)) throw IOException("Cannot rename ${file.name}")
        return target
    }

    /** A name that is free in [folder]: "film.mp4", then "film (1).mp4". Nothing is overwritten. */
    fun freeTarget(folder: File, name: String, isDirectory: Boolean): File {
        var target = File(folder, name)
        val dot = if (isDirectory) -1 else name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val extension = if (dot > 0) name.substring(dot) else ""
        var n = 1
        while (target.exists()) target = File(folder, "$base (${n++})$extension")
        return target
    }

    /** True when [child] is [parent] or lies inside it. */
    fun isInside(child: File, parent: File): Boolean {
        val outer = parent.canonicalPath
        val inner = child.canonicalPath
        return inner == outer || inner.startsWith(outer.trimEnd('/') + "/")
    }

    /** Total bytes of a file or folder. Links are not followed. */
    fun size(file: File): Long = when {
        isLink(file) -> 0
        file.isDirectory -> file.listFiles()?.sumOf { size(it) } ?: 0
        else -> file.length()
    }

    /** Deletes a file or folder. A link is removed without touching what it points to. */
    fun delete(file: File) {
        if (file.isDirectory && !isLink(file)) {
            val children = file.listFiles() ?: throw IOException("Cannot read ${file.name}")
            children.forEach { delete(it) }
        }
        if (!file.delete() && file.exists()) throw IOException("Cannot delete ${file.name}")
    }

    /**
     * Copies [source] into [folder] and returns the new file or folder. [progress] receives the
     * bytes just written. A failed or cancelled copy removes what it had created.
     */
    fun copy(source: File, folder: File, progress: (Long) -> Unit, cancelled: () -> Boolean): File {
        if (!source.exists()) throw IOException("${source.name} is no longer there")
        if (source.isDirectory && isInside(folder, source)) {
            throw IOException("A folder cannot be copied into itself")
        }
        val target = freeTarget(folder, source.name, source.isDirectory)
        try {
            copyTree(source, target, progress, cancelled)
        } catch (e: IOException) {
            runCatching { delete(target) }
            throw e
        }
        return target
    }

    private fun copyTree(source: File, target: File, progress: (Long) -> Unit, cancelled: () -> Boolean) {
        if (cancelled()) throw FileCancelled()
        if (source.isDirectory) {
            if (!target.mkdir()) throw IOException("Cannot create ${target.name}")
            val children = source.listFiles() ?: throw IOException("Cannot read ${source.name}")
            for (child in children) {
                // Links are skipped: following one could loop for ever.
                if (!isLink(child)) copyTree(child, File(target, child.name), progress, cancelled)
            }
        } else {
            // Written under a temporary name so a half copied video never looks complete.
            val part = File(target.parentFile, ".hipotv-${System.nanoTime()}.part")
            try {
                source.inputStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(1 shl 20)
                        while (true) {
                            if (cancelled()) throw FileCancelled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            progress(count.toLong())
                        }
                        output.fd.sync()
                    }
                }
                if (part.length() != source.length()) throw IOException("${source.name} was not copied completely")
                if (!part.renameTo(target)) throw IOException("Cannot create ${target.name}")
                target.setLastModified(source.lastModified())
            } finally {
                part.delete()
            }
        }
    }

    /**
     * Moves [source] into [folder]. On one drive this is a rename. Across drives the original
     * is deleted only after the whole copy has succeeded.
     */
    fun move(source: File, folder: File, progress: (Long) -> Unit, cancelled: () -> Boolean): File {
        if (!source.exists()) throw IOException("${source.name} is no longer there")
        if (source.parentFile?.canonicalPath == folder.canonicalPath) return source
        if (source.isDirectory && isInside(folder, source)) {
            throw IOException("A folder cannot be moved into itself")
        }
        if (cancelled()) throw FileCancelled()
        val target = freeTarget(folder, source.name, source.isDirectory)
        if (source.renameTo(target)) return target
        if (containsLink(source)) throw IOException("${source.name} contains links and cannot move to another drive")
        val copied = copy(source, folder, progress, cancelled)
        delete(source)
        return copied
    }

    private fun containsLink(file: File): Boolean =
        isLink(file) || (file.isDirectory && file.listFiles()?.any { containsLink(it) } == true)

    /** Names containing [query] anywhere under [folder], stopping after [limit] results. */
    fun search(folder: File, query: String, showHidden: Boolean, limit: Int, cancelled: () -> Boolean): List<File> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val found = ArrayList<File>()
        val pending = ArrayDeque(listOf(folder))
        while (pending.isNotEmpty() && found.size < limit && !cancelled()) {
            for (file in pending.removeFirst().listFiles().orEmpty()) {
                if (!showHidden && file.name.startsWith('.')) continue
                if (file.name.contains(text, ignoreCase = true)) found.add(file)
                if (file.isDirectory && !isLink(file)) pending.add(file)
                if (found.size >= limit) break
            }
        }
        return found
    }

    /** Path of [file] below [root], or null when it is not inside it. */
    fun relativePath(file: File, root: File): String? {
        val base = root.path.trimEnd('/') + "/"
        return if (file.path.startsWith(base)) file.path.removePrefix(base) else null
    }

    /**
     * Where a library entry lives after [from] was renamed or moved to [to]. Both are paths below
     * their drive. Null when the entry was not affected.
     */
    fun movedPath(path: String, from: String, to: String): String? = when {
        path == from -> to
        path.startsWith("$from/") -> to + path.removePrefix(from)
        else -> null
    }
}
