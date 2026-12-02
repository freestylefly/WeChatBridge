package com.xiangming.wechatbridge.saf

import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * In-memory SAF provider. Like `ExternalStorageProvider`, `create` on a taken
 * name gives `name (1).ext`; [renameOnCreate] forces another name, [beforeCreate]
 * runs first (a concurrent writer), and "w" without "t" overwrites in place
 * without truncating, as some providers do. Without [granted] queries return
 * null and mutations throw, as a revoked grant does.
 */
class FakeDocumentOps(rootName: String = "Vault") : DocumentOps {
    class Node(val id: String, var name: String, val isDirectory: Boolean, val parent: String?) {
        var bytes: ByteArray = ByteArray(0)
    }

    val nodes = LinkedHashMap<String, Node>()
    var granted = true
    var renameOnCreate: ((name: String) -> String?)? = null
    var beforeCreate: ((parentId: String, name: String) -> Unit)? = null
    var failWritesAfter: Int? = null
    val created = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    val outputModes = mutableListOf<String>()
    private var nextId = 0

    override val rootId: String = "root"

    init {
        nodes[rootId] = Node(rootId, rootName, isDirectory = true, parent = null)
    }

    override fun hasPermission(): Boolean = granted

    override fun stat(id: String): DocumentOps.Doc? = if (!granted) null else nodes[id]?.doc()

    override fun children(id: String): List<DocumentOps.Doc>? {
        if (!granted) return null
        val node = nodes[id]?.takeIf { it.isDirectory } ?: return null
        return nodes.values.filter { it.parent == node.id }.map { it.doc() }
    }

    override fun create(parentId: String, mimeType: String, name: String): DocumentOps.Doc {
        guard()
        beforeCreate?.invoke(parentId, name)
        val parent = nodes[parentId]?.takeIf { it.isDirectory } ?: throw IOException("no parent $parentId")
        var actual = renameOnCreate?.invoke(name) ?: name
        val siblings = nodes.values.filter { it.parent == parent.id }.map { it.name }.toSet()
        if (actual in siblings) {
            val dot = actual.lastIndexOf('.').takeIf { it > 0 && mimeType != DocumentOps.DIRECTORY_MIME }
            val base = if (dot == null) actual else actual.substring(0, dot)
            val ext = if (dot == null) "" else actual.substring(dot)
            var n = 1
            while ("$base ($n)$ext" in siblings) n++
            actual = "$base ($n)$ext"
        }
        val node = add(parent.id, actual, mimeType == DocumentOps.DIRECTORY_MIME)
        created += node.id
        return node.doc()
    }

    override fun delete(id: String) {
        guard()
        val node = nodes[id] ?: throw IOException("no such document $id")
        nodes.values.filter { it.parent == node.id }.map { it.id }.forEach { delete(it) }
        nodes.remove(id)
        deleted += id
    }

    override fun openOutput(id: String, mode: String): OutputStream {
        guard()
        val node = nodes[id]?.takeIf { !it.isDirectory } ?: throw IOException("cannot write $id")
        outputModes += mode
        val limit = failWritesAfter
        return object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (limit != null && size() + len > limit) throw IOException("disk full")
                super.write(b, off, len)
            }

            override fun close() {
                val written = toByteArray()
                node.bytes = if ('t' in mode || written.size >= node.bytes.size) {
                    written
                } else {
                    written + node.bytes.copyOfRange(written.size, node.bytes.size)
                }
            }
        }
    }

    override fun openInput(id: String): InputStream {
        guard()
        val node = nodes[id]?.takeIf { !it.isDirectory } ?: throw IOException("cannot read $id")
        return ByteArrayInputStream(node.bytes)
    }

    // region Test helpers

    fun add(parentId: String, name: String, directory: Boolean, text: String? = null): Node {
        val node = Node("doc${nextId++}", name, directory, parentId)
        if (text != null) node.bytes = text.toByteArray()
        nodes[node.id] = node
        return node
    }

    fun find(path: String): Node? {
        var at = nodes.getValue(rootId)
        if (path.isEmpty()) return at
        for (part in path.split('/')) {
            at = nodes.values.firstOrNull { it.parent == at.id && it.name == part } ?: return null
        }
        return at
    }

    fun text(path: String): String? = find(path)?.takeIf { !it.isDirectory }?.bytes?.toString(Charsets.UTF_8)

    fun names(path: String): List<String> {
        val dir = find(path) ?: return emptyList()
        return nodes.values.filter { it.parent == dir.id }.map { it.name }.sorted()
    }

    // endregion

    private fun guard() {
        if (!granted) throw IOException("permission lost", SecurityException("revoked"))
    }

    private fun Node.doc() = DocumentOps.Doc(id, name, isDirectory)
}

/** Persisted grants and one [FakeDocumentOps] per tree. */
class FakeTreeHost : TreeHost {
    val persisted = LinkedHashSet<Uri>()
    val released = mutableListOf<Uri>()
    val trees = LinkedHashMap<Uri, FakeDocumentOps>()
    var refuse = false

    fun tree(uri: Uri): FakeDocumentOps = trees.getOrPut(uri) { FakeDocumentOps(uri.lastPathSegment ?: "Tree") }

    fun revoke(uri: Uri) {
        persisted -= uri
        trees[uri]?.granted = false
    }

    override fun persistedWritableTrees(): Set<Uri> = persisted.toSet()

    override fun takePermission(tree: Uri) {
        if (refuse) throw SecurityException("no persistable grant offered")
        persisted += tree
        tree(tree).granted = true
    }

    override fun releasePermission(tree: Uri) {
        persisted -= tree
        released += tree
    }

    override fun documents(tree: Uri): DocumentOps = tree(tree)
}
