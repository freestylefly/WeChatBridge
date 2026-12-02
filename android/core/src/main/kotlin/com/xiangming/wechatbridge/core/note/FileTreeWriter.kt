package com.xiangming.wechatbridge.core.note

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import java.util.stream.Collectors

/**
 * [TreeWriter] over a local directory (java.nio.file), for tests and JVM use.
 * New files are created with `CREATE_NEW`, so an existing file, directory or
 * dangling link always counts as a taken name and concurrent writers never
 * overwrite each other. Rollback compares the file key (device + inode), so a
 * file another writer put in place is never removed.
 */
class FileTreeWriter(private val root: Path) : TreeWriter {
    constructor(root: File) : this(root.toPath())

    override fun isWritableRoot(): Boolean = Files.isDirectory(root) && Files.isWritable(root)

    override fun exists(path: String): Boolean = Files.exists(resolve(path), LinkOption.NOFOLLOW_LINKS)

    override fun isDirectory(path: String): Boolean = Files.isDirectory(resolve(path))

    override fun list(path: String): List<String>? {
        val dir = resolve(path)
        if (!Files.isDirectory(dir)) return null
        return try {
            Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.collect(Collectors.toList()) }
        } catch (_: IOException) {
            null
        }
    }

    override fun createDirectory(path: String) {
        val dir = resolve(path)
        if (Files.isDirectory(dir)) return
        try {
            Files.createDirectory(dir)
        } catch (e: FileAlreadyExistsException) {
            if (!Files.isDirectory(dir)) throw e
        }
    }

    override fun readText(path: String): String? {
        val file = resolve(path)
        if (!Files.isRegularFile(file)) return null
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(Files.readAllBytes(file)))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    override fun createNew(dir: String, name: String, write: (OutputStream) -> Unit): TreeWriter.Created? {
        val parent = resolve(dir)
        if (!Files.isDirectory(parent)) throw NoSuchFileException(parent.toString(), null, "not a directory")
        val relative = TreeWriter.join(dir, name)
        val file = resolve(relative)
        val channel = try {
            FileChannel.open(
                file,
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS,
            )
        } catch (_: FileAlreadyExistsException) {
            return null
        }
        val created = TreeWriter.Created(relative, fileKey(file))
        try {
            channel.use {
                val stream = Channels.newOutputStream(it)
                write(stream)
                stream.flush()
                it.force(true)
            }
        } catch (e: Throwable) {
            try {
                remove(created)
            } catch (cleanup: IOException) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
        return created
    }

    override fun replaceText(path: String, text: String) {
        val file = resolve(path)
        val temp = file.resolveSibling(".wechatbridge-${UUID.randomUUID()}.tmp")
        try {
            FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS).use {
                it.write(ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)))
                it.force(true)
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    override fun remove(created: TreeWriter.Created) {
        val file = resolve(created.path)
        val attributes = try {
            Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            return
        }
        if (attributes.isDirectory) return
        if (created.identity != null && attributes.fileKey() != created.identity) return
        try {
            Files.delete(file)
        } catch (_: NoSuchFileException) {
            // Already gone.
        }
    }

    private fun fileKey(file: Path): Any? = try {
        Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()
    } catch (_: IOException) {
        null
    }

    private fun resolve(path: String): Path {
        if (path.isEmpty()) return root
        val parts = path.split('/')
        require(parts.all { it.isNotEmpty() && it != "." && it != ".." && '\u0000' !in it }) { "invalid tree path: $path" }
        return parts.fold(root) { at, part -> at.resolve(part) }
    }
}
