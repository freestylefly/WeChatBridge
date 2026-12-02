package com.xiangming.wechatbridge.saf

import com.xiangming.wechatbridge.core.note.TreeWriter
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * [TreeWriter] over a SAF tree (an Obsidian vault or a folder the user picked),
 * through [DocumentOps]. Paths are resolved by walking display names from the
 * tree root, one `children` query per level.
 *
 * The conventions `TreeWriter` leaves to SAF implementations (A1.8):
 * - [createNew] looks for the name first; when the provider still gives the
 *   new document another name (`name (1).md`: someone created the name in
 *   between), that document is deleted again and null is returned. A name the
 *   provider changes for any other reason (sanitizing) throws, so
 *   `createUnique` does not spin through 10 000 numbers.
 * - [replaceText] opens with "wt": "w" alone does not truncate on some providers.
 * - [remove] deletes only the document this writer created (same document id),
 *   never a directory.
 * - [isWritableRoot] requires the persisted grant, and a root directory that
 *   still accepts new documents.
 *
 * Blocking provider IO: call off the main thread.
 */
class SafTreeWriter(private val ops: DocumentOps) : TreeWriter {
    override fun isWritableRoot(): Boolean {
        if (!ops.hasPermission()) return false
        val root = ops.stat(ops.rootId) ?: return false
        return root.isDirectory && root.canCreate
    }

    override fun exists(path: String): Boolean = resolve(path) != null

    override fun isDirectory(path: String): Boolean = resolve(path)?.isDirectory == true

    override fun list(path: String): List<String>? {
        val dir = resolve(path)?.takeIf { it.isDirectory } ?: return null
        return ops.children(dir.id)?.map { it.name }
    }

    override fun createDirectory(path: String) {
        val (parentPath, name) = split(path)
        val parent = directory(parentPath)
        val existing = child(parent, name)
        if (existing != null) {
            if (existing.isDirectory) return
            throw IOException("a file is in the way: $path")
        }
        val created = ops.create(parent.id, DocumentOps.DIRECTORY_MIME, name)
        if (created.name == name && created.isDirectory) return
        // Renamed ("name (1)"): another writer made the directory meanwhile, or the provider rewrote the name.
        ops.delete(created.id)
        if (child(parent, name)?.isDirectory == true) return
        throw IOException("provider renamed directory $name to ${created.name}")
    }

    override fun readText(path: String): String? {
        val doc = resolve(path)?.takeIf { !it.isDirectory } ?: return null
        return try {
            val bytes = ops.openInput(doc.id).use { it.readBytes() }
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            null
        } catch (_: IOException) {
            null
        }
    }

    override fun createNew(dir: String, name: String, write: (OutputStream) -> Unit): TreeWriter.Created? {
        val parent = directory(dir)
        if (child(parent, name) != null) return null
        val doc = ops.create(parent.id, DocumentOps.FILE_MIME, name)
        if (doc.name != name || doc.isDirectory) {
            ops.delete(doc.id)
            // Taken in between: the caller numbers on. Otherwise the provider will never take this name.
            if (child(parent, name) != null) return null
            throw IOException("provider renamed $name to ${doc.name}")
        }
        val created = TreeWriter.Created(TreeWriter.join(dir, name), doc.id)
        try {
            ops.openOutput(doc.id, "w").use { output ->
                write(output)
                output.flush()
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
        val doc = resolve(path)?.takeIf { !it.isDirectory } ?: throw FileNotFoundException(path)
        ops.openOutput(doc.id, "wt").use { output ->
            output.write(text.toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    override fun remove(created: TreeWriter.Created) {
        val doc = resolve(created.path) ?: return
        if (doc.isDirectory) return
        if (created.identity != null && doc.id != created.identity) return
        try {
            ops.delete(doc.id)
        } catch (e: IOException) {
            if (resolve(created.path)?.id == doc.id) throw e
        }
    }

    // region Paths

    private fun split(path: String): Pair<String, String> {
        val parts = components(path)
        require(parts.isNotEmpty()) { "the root has no parent" }
        return parts.dropLast(1).joinToString("/") to parts.last()
    }

    private fun components(path: String): List<String> {
        if (path.isEmpty()) return emptyList()
        val parts = path.split('/')
        require(parts.all { it.isNotEmpty() && it != "." && it != ".." && '\u0000' !in it }) { "invalid tree path: $path" }
        return parts
    }

    private fun child(parent: DocumentOps.Doc, name: String): DocumentOps.Doc? =
        ops.children(parent.id)?.firstOrNull { it.name == name }

    /** The document at [path], or null when any level is missing or unreadable. */
    private fun resolve(path: String): DocumentOps.Doc? {
        var at = ops.stat(ops.rootId) ?: return null
        for (part in components(path)) {
            if (!at.isDirectory) return null
            at = child(at, part) ?: return null
        }
        return at
    }

    private fun directory(path: String): DocumentOps.Doc =
        resolve(path)?.takeIf { it.isDirectory } ?: throw FileNotFoundException("not a directory: ${path.ifEmpty { "/" }}")

    // endregion
}
