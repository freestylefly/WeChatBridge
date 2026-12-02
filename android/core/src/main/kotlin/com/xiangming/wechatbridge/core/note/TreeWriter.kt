package com.xiangming.wechatbridge.core.note

import java.io.IOException
import java.io.OutputStream

/**
 * A folder tree the user picked (an Obsidian vault, or any folder) that notes
 * are written into. :core only talks to this interface: on Android the app
 * implements it with SAF (`DocumentsContract` on a tree URI), tests and JVM
 * callers use [FileTreeWriter].
 *
 * Paths are relative to the tree root, `/`-separated, never starting or
 * ending with `/`, with no empty, `.` or `..` component; `""` is the root
 * itself. Names reaching an implementation are already sanitized by
 * `DisplayName.sanitize`.
 *
 * Deliberately small so SAF can implement it: no rename, no random access,
 * no atomic replace is required. Name collisions are reported by [createNew]
 * returning null; the caller picks the next name.
 */
interface TreeWriter {
    /** A file this writer created, with whatever lets [remove] tell it apart from a later replacement. */
    data class Created(val path: String, val identity: Any? = null)

    /**
     * The root still exists, is a directory, and can be written (SAF: the
     * persisted permission is still granted). False is reported to the user as
     * "pick the folder again"; the root is never recreated.
     */
    fun isWritableRoot(): Boolean

    /** Any entry at [path], including a dangling link or a directory. */
    fun exists(path: String): Boolean

    fun isDirectory(path: String): Boolean

    /** Child names of the directory at [path]; null when it is not a directory. */
    fun list(path: String): List<String>?

    /**
     * Creates one directory level. Succeeds when a directory already exists at
     * [path]; throws [IOException] when a file is in the way or the parent is
     * missing.
     */
    @Throws(IOException::class)
    fun createDirectory(path: String)

    /**
     * Text of the regular file at [path] when it decodes as UTF-8; null when
     * there is no such file or it cannot be read.
     */
    fun readText(path: String): String?

    /**
     * Creates the file [name] inside directory [dir] only if no entry of that
     * name exists, then lets [write] fill it. Returns null, touching nothing,
     * when the name is taken — an implementation must not silently pick
     * another name (SAF's `createDocument` appends " (1)": check, and delete
     * what it created under a different name). When [write] throws, the
     * partial file is removed (unless something else has since replaced it)
     * and the exception is rethrown. Throws [IOException] when [dir] is not a
     * writable directory.
     */
    @Throws(IOException::class)
    fun createNew(dir: String, name: String, write: (OutputStream) -> Unit): Created?

    /** Replaces the whole content of the existing file at [path]. Atomicity is best-effort. */
    @Throws(IOException::class)
    fun replaceText(path: String, text: String)

    /**
     * Removes a file this writer created, as part of rolling back. Does nothing
     * when it is already gone or has been replaced by another writer (never
     * remove someone else's file, never a directory). Throws [IOException]
     * when the removal itself fails.
     */
    @Throws(IOException::class)
    fun remove(created: Created)

    /** Creates every missing level of [path]. */
    @Throws(IOException::class)
    fun createDirectories(path: String) {
        if (path.isEmpty()) return
        val parts = path.split('/')
        for (end in 1..parts.size) createDirectory(parts.subList(0, end).joinToString("/"))
    }

    /**
     * [createNew] under the first free name `numbering(name, n)` yields for
     * n = 1, 2, 3, …
     */
    @Throws(IOException::class)
    fun createUnique(
        dir: String,
        name: String,
        numbering: (name: String, number: Int) -> String,
        write: (OutputStream) -> Unit,
    ): Created {
        var number = 1
        while (number <= MAX_NUMBER) {
            createNew(dir, numbering(name, number), write)?.let { return it }
            number += 1
        }
        throw IOException("no free name for $name in ${dir.ifEmpty { "/" }}")
    }

    companion object {
        /** A guard against an implementation that reports every name as taken. */
        const val MAX_NUMBER = 10_000

        fun join(dir: String, name: String): String = if (dir.isEmpty()) name else "$dir/$name"
    }
}
