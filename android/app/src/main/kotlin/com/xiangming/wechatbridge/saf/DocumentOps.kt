package com.xiangming.wechatbridge.saf

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The handful of `DocumentsContract` calls [SafTreeWriter] needs, over one
 * picked tree. Documents are addressed by their document id (a String), so the
 * writer and its tests never touch `Uri` or a `ContentResolver`; production is
 * [ContentDocumentOps], tests use an in-memory fake.
 *
 * Queries return null when the provider refuses or the document is gone;
 * mutations throw [IOException] (a revoked grant's `SecurityException`
 * included).
 */
interface DocumentOps {
    data class Doc(
        val id: String,
        /** `COLUMN_DISPLAY_NAME`: the name the provider actually gave it. */
        val name: String,
        val isDirectory: Boolean,
        /** `FLAG_DIR_SUPPORTS_CREATE` (directories only). */
        val canCreate: Boolean = isDirectory,
    )

    /** The tree's own document id (`getTreeDocumentId`). */
    val rootId: String

    /** The persisted read + write grant for the tree is still held. */
    fun hasPermission(): Boolean

    fun stat(id: String): Doc?

    /** Children of the directory [id]; null when it cannot be listed. */
    fun children(id: String): List<Doc>?

    /**
     * `DocumentsContract.createDocument`. The provider may give the new
     * document another name (`name (1).md` on a clash, or a sanitized one);
     * the returned [Doc.name] is what it really is called.
     */
    @Throws(IOException::class)
    fun create(parentId: String, mimeType: String, name: String): Doc

    @Throws(IOException::class)
    fun delete(id: String)

    /** [mode] as `ContentResolver.openOutputStream`: "w" or "wt". */
    @Throws(IOException::class)
    fun openOutput(id: String, mode: String): OutputStream

    @Throws(IOException::class)
    fun openInput(id: String): InputStream

    companion object {
        /** Not `text/markdown`: some providers append an extension they derive from the MIME type. */
        const val FILE_MIME = "application/octet-stream"
        /** `Document.MIME_TYPE_DIR`. */
        const val DIRECTORY_MIME = "vnd.android.document/directory"
    }
}

/** [DocumentOps] over a tree URI from `ACTION_OPEN_DOCUMENT_TREE`. */
class ContentDocumentOps(
    private val resolver: ContentResolver,
    private val tree: Uri,
    private val permission: () -> Boolean,
) : DocumentOps {
    override val rootId: String = DocumentsContract.getTreeDocumentId(tree)

    override fun hasPermission(): Boolean = permission()

    private fun uri(id: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    override fun stat(id: String): DocumentOps.Doc? = query(uri(id)).firstOrNull()

    override fun children(id: String): List<DocumentOps.Doc>? =
        queryOrNull(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id))

    override fun create(parentId: String, mimeType: String, name: String): DocumentOps.Doc = io {
        val created = DocumentsContract.createDocument(resolver, uri(parentId), mimeType, name)
            ?: throw IOException("provider refused to create $name")
        val id = DocumentsContract.getDocumentId(created)
        stat(id) ?: DocumentOps.Doc(id, name, mimeType == DocumentOps.DIRECTORY_MIME)
    }

    override fun delete(id: String) {
        io { if (!DocumentsContract.deleteDocument(resolver, uri(id))) throw IOException("provider refused to delete $id") }
    }

    override fun openOutput(id: String, mode: String): OutputStream = io {
        resolver.openOutputStream(uri(id), mode) ?: throw IOException("cannot open $id for writing")
    }

    override fun openInput(id: String): InputStream = io {
        resolver.openInputStream(uri(id)) ?: throw IOException("cannot open $id")
    }

    private fun query(uri: Uri): List<DocumentOps.Doc> = queryOrNull(uri).orEmpty()

    private fun queryOrNull(uri: Uri): List<DocumentOps.Doc>? = try {
        resolver.query(uri, PROJECTION, null, null, null)?.use(::read)
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }

    private fun read(cursor: Cursor): List<DocumentOps.Doc> {
        val docs = ArrayList<DocumentOps.Doc>(cursor.count.coerceAtLeast(0))
        while (cursor.moveToNext()) {
            val id = cursor.getString(0) ?: continue
            val name = cursor.getString(1) ?: continue
            val directory = cursor.getString(2) == Document.MIME_TYPE_DIR
            val flags = if (cursor.isNull(3)) 0 else cursor.getInt(3)
            docs += DocumentOps.Doc(id, name, directory, directory && flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
        }
        return docs
    }

    /** A revoked grant or a vanished document surfaces as [IOException], as [DocumentOps] promises. */
    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (e: SecurityException) {
        throw IOException("permission lost", e)
    } catch (e: IllegalArgumentException) {
        throw FileNotFoundException(e.message).apply { initCause(e) }
    } catch (e: IllegalStateException) {
        throw IOException(e.message, e)
    } catch (e: UnsupportedOperationException) {
        throw IOException(e.message, e)
    }

    private companion object {
        val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_FLAGS,
        )
    }
}
