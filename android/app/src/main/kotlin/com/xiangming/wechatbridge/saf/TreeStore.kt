package com.xiangming.wechatbridge.saf

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.note.NoteDelivery
import com.xiangming.wechatbridge.core.note.TreeWriter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where one of the two write roots stands. */
enum class TreeStatus {
    /** Never picked (or cleared): ask the user to pick one. */
    NOT_CHOSEN,

    /** Picked, the persisted grant is held and the root is a writable directory. */
    GRANTED,

    /**
     * Picked once, but the grant is gone (revoked in system settings, the app
     * reinstalled, the provider removed) or the folder itself is gone. Ask the
     * user to pick it again; never recreate it.
     */
    LOST,
}

/**
 * The platform half of [TreeStore]: persisted URI grants and document access.
 * Production is [ContentTreeHost]; tests pass a fake.
 */
interface TreeHost {
    /** Trees whose persisted grant includes write. */
    fun persistedWritableTrees(): Set<Uri>

    /** `takePersistableUriPermission` for read + write; throws `SecurityException` when not offered. */
    fun takePermission(tree: Uri)

    fun releasePermission(tree: Uri)

    fun documents(tree: Uri): DocumentOps
}

class ContentTreeHost(context: Context) : TreeHost {
    private val resolver = context.applicationContext.contentResolver

    override fun persistedWritableTrees(): Set<Uri> =
        resolver.persistedUriPermissions.filter { it.isWritePermission && it.isReadPermission }.map { it.uri }.toSet()

    override fun takePermission(tree: Uri) {
        resolver.takePersistableUriPermission(tree, FLAGS)
    }

    override fun releasePermission(tree: Uri) {
        resolver.releasePersistableUriPermission(tree, FLAGS)
    }

    override fun documents(tree: Uri): DocumentOps =
        ContentDocumentOps(resolver, tree) { tree in persistedWritableTrees() }

    private companion object {
        const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}

/**
 * The two SAF roots notes are written into: the Obsidian vault
 * ([TargetKind.VAULT]) and the default folder ([TargetKind.FOLDER]), each with
 * its subfolder name. Android counterpart of iOS `FolderBookmark` plus the
 * `obsidianBookmark` / `folderBookmark` / `…Subfolder` preferences.
 *
 * The tree URIs are kept in their own SharedPreferences file (not DataStore:
 * reads happen on the write path, off the main thread, and must be
 * synchronous). The grant itself lives in the system; [status] checks both.
 *
 * [status], [folderName], [grant] and [writer] do provider IO: call them off
 * the main thread.
 */
class TreeStore(private val prefs: SharedPreferences, private val host: TreeHost) {
    data class Root(
        val kind: TargetKind,
        /** The picked tree; null when never picked. */
        val uri: Uri?,
        /** As the user typed it; empty means [NoteDelivery.DEFAULT_FOLDER]. */
        val subfolder: String,
    ) {
        /** The folder inside the root that notes go to, for display. */
        val effectiveSubfolder: String get() = subfolder.trim().ifEmpty { NoteDelivery.DEFAULT_FOLDER }
    }

    private val lock = Any()
    private val _roots = MutableStateFlow(read())

    /** Both roots as stored; [status] says whether a stored one still works. */
    val roots: StateFlow<Map<TargetKind, Root>> = _roots.asStateFlow()

    fun root(kind: TargetKind): Root = _roots.value.getValue(requireSaf(kind))

    fun status(kind: TargetKind): TreeStatus {
        val uri = root(kind).uri ?: return TreeStatus.NOT_CHOSEN
        if (uri !in safe { host.persistedWritableTrees() }.orEmpty()) return TreeStatus.LOST
        val writable = safe { SafTreeWriter(host.documents(uri)).isWritableRoot() } ?: false
        return if (writable) TreeStatus.GRANTED else TreeStatus.LOST
    }

    /** The root folder's display name, for 「写入：Vault/微信流」; null when unknown. */
    fun folderName(kind: TargetKind): String? {
        val uri = root(kind).uri ?: return null
        return safe { host.documents(uri).let { ops -> ops.stat(ops.rootId)?.name } }
    }

    /** A writer when [status] is [TreeStatus.GRANTED]; null otherwise. */
    fun writer(kind: TargetKind): TreeWriter? {
        if (status(kind) != TreeStatus.GRANTED) return null
        val uri = root(kind).uri ?: return null
        return SafTreeWriter(host.documents(uri))
    }

    /**
     * Keeps [tree] (fresh from `OpenDocumentTree`) as the root for [kind]:
     * takes the persisted grant, stores the URI, releases the previous root's
     * grant unless the other kind still uses it. Returns the resulting status;
     * a refused grant leaves the previous root in place.
     */
    fun grant(kind: TargetKind, tree: Uri): TreeStatus {
        requireSaf(kind)
        try {
            host.takePermission(tree)
        } catch (_: SecurityException) {
            return TreeStatus.LOST
        } catch (_: IllegalArgumentException) {
            return TreeStatus.LOST
        }
        val previous = synchronized(lock) {
            val old = root(kind).uri
            prefs.edit().putString(uriKey(kind), tree.toString()).apply()
            update(kind) { it.copy(uri = tree) }
            old
        }
        releaseIfUnused(previous, tree)
        return status(kind)
    }

    /** Forgets the root for [kind] and gives its grant back. */
    fun clear(kind: TargetKind) {
        val previous = synchronized(lock) {
            val old = root(kind).uri
            prefs.edit().remove(uriKey(kind)).apply()
            update(kind) { it.copy(uri = null) }
            old
        }
        releaseIfUnused(previous, null)
    }

    fun setSubfolder(kind: TargetKind, subfolder: String) {
        synchronized(lock) {
            prefs.edit().putString(subfolderKey(requireSaf(kind)), subfolder).apply()
            update(kind) { it.copy(subfolder = subfolder) }
        }
    }

    private fun releaseIfUnused(previous: Uri?, replacement: Uri?) {
        if (previous == null || previous == replacement) return
        if (_roots.value.values.any { it.uri == previous }) return
        safe { host.releasePermission(previous) }
    }

    private fun update(kind: TargetKind, edit: (Root) -> Root) {
        _roots.value = _roots.value + (kind to edit(_roots.value.getValue(kind)))
    }

    private fun read(): Map<TargetKind, Root> = KINDS.associateWith { kind ->
        Root(
            kind = kind,
            uri = prefs.getString(uriKey(kind), null)?.let(Uri::parse),
            subfolder = prefs.getString(subfolderKey(kind), null).orEmpty(),
        )
    }

    private fun requireSaf(kind: TargetKind): TargetKind {
        require(kind in KINDS) { "$kind is not written through SAF" }
        return kind
    }

    /** A provider that crashes or refuses is treated as unavailable, never as a crash. */
    private inline fun <T> safe(block: () -> T): T? = try {
        block()
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: java.io.IOException) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    }

    companion object {
        const val FILE_NAME = "saf_trees"
        val KINDS = listOf(TargetKind.VAULT, TargetKind.FOLDER)

        private fun uriKey(kind: TargetKind) = "${kind.name.lowercase()}.tree"
        private fun subfolderKey(kind: TargetKind) = "${kind.name.lowercase()}.subfolder"

        fun create(context: Context): TreeStore = TreeStore(
            prefs = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE),
            host = ContentTreeHost(context),
        )
    }
}
