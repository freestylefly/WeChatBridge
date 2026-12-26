package com.xiangming.wechatbridge.core.inbox

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.util.UUID

/** File helpers shared by the writer and the reader. Never follow symlinks. */
internal object InboxFiles {
    fun isHidden(file: File): Boolean = file.name.startsWith(".")

    /** Non-hidden children, or empty when the directory is missing or unreadable. */
    fun children(directory: File): List<File> =
        directory.listFiles()?.filterNot(::isHidden).orEmpty()

    /**
     * Foundation's `Data.write(options: .atomic)`: a hidden sibling is written,
     * flushed and renamed over the target, so the target is never observed
     * truncated.
     */
    @Throws(IOException::class)
    fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = target.absoluteFile.parentFile
        val temporary = File(parent, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            temporary.delete()
            throw e
        }
    }

    /** Removes a tree without descending through symlinks. Throws if [root] is absent. */
    @Throws(IOException::class)
    fun removeTree(root: File) {
        val path = root.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            throw java.nio.file.NoSuchFileException(root.path)
        }
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    /**
     * The newest modification time anywhere in the tree, the root included.
     * Hidden entries are skipped, as `FileManager.enumerator(.skipsHiddenFiles)` does.
     */
    fun newestModificationTime(root: File): Instant? {
        var newest: Instant? = null
        val rootPath = root.toPath()
        fun consider(attrs: BasicFileAttributes) {
            val time = attrs.lastModifiedTime().toInstant()
            if (newest == null || time > newest) newest = time
        }
        try {
            Files.walkFileTree(rootPath, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (dir != rootPath && isHidden(dir.toFile())) return FileVisitResult.SKIP_SUBTREE
                    consider(attrs)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (file == rootPath || !isHidden(file.toFile())) consider(attrs)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    FileVisitResult.CONTINUE
            })
        } catch (_: IOException) {
            // Whatever was seen before the failure still counts.
        }
        return newest
    }
}
