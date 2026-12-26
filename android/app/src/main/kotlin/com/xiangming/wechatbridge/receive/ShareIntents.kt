package com.xiangming.wechatbridge.receive

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/** Turns a receiving [Intent] into [ShareItem]s. */
object ShareIntents {
    /** Activity-alias class name of 「分批收集到微信流」 (see AndroidManifest.xml). */
    const val COLLECT_ALIAS = "com.xiangming.wechatbridge.receive.CollectAlias"

    fun isCollectEntry(intent: Intent): Boolean = intent.component?.className == COLLECT_ALIAS

    fun items(context: Context, intent: Intent): List<ShareItem> {
        val resolver = context.contentResolver
        val primary: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            else -> emptyList()
        }
        val clip = intent.clipData
        val clipUris = buildList { if (clip != null) for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(::add) }
        val uris = merge(primary, clipUris).filter { isAcceptable(context, it) }
        // A concrete intent type describes a single item; for several it may be the common parent.
        val intentType = intent.type?.takeIf { MimeTypes.isConcrete(it) && uris.size == 1 }
        if (uris.isNotEmpty()) {
            return uris.map { uri -> ContentStreamItem(resolver, uri, intentType) }
        }

        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                ?: clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            if (!text.isNullOrBlank()) {
                val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString()
                return listOf(ShareItem.Text(text, subject))
            }
        }
        return emptyList()
    }

    /** EXTRA_STREAM first, then ClipData; each URI once, sender's order kept. */
    fun <T> merge(primary: List<T>, clip: List<T>): List<T> = LinkedHashSet<T>().apply {
        addAll(primary)
        addAll(clip)
    }.toList()

    /**
     * Only `content://` and `file://`, and never one that points back into this
     * app: another app must not be able to make us copy our own private files
     * (or our FileProvider's delivery copies) into the inbox and out again.
     */
    internal fun isAcceptable(context: Context, uri: Uri): Boolean = when (uri.scheme?.lowercase()) {
        ContentResolver.SCHEME_CONTENT -> {
            val authority = uri.authority.orEmpty()
            authority != context.packageName && !authority.startsWith("${context.packageName}.")
        }
        ContentResolver.SCHEME_FILE -> {
            val path = uri.path
            if (path == null) {
                false
            } else {
                val canonical = runCatching { File(path).canonicalPath }.getOrNull()
                val ownRoots = listOfNotNull(context.applicationInfo.dataDir, context.filesDir.parent, context.cacheDir.parent)
                    .mapNotNull { runCatching { File(it).canonicalPath }.getOrNull() }
                canonical != null && ownRoots.none { canonical == it || canonical.startsWith("$it/") }
            }
        }
        else -> false
    }
}

/** A [ShareItem.Stream] read through [ContentResolver]. */
class ContentStreamItem(
    private val resolver: ContentResolver,
    val uri: Uri,
    private val intentType: String?,
) : ShareItem.Stream {
    override val mimeType: String? by lazy {
        val own = runCatching { resolver.getType(uri) }.getOrNull()
        own?.takeIf { MimeTypes.isConcrete(it) } ?: intentType ?: own
    }

    override val loadStrategy: LoadStrategy =
        if (uri.scheme.equals(ContentResolver.SCHEME_FILE, ignoreCase = true)) LoadStrategy.FILE_URL
        else LoadStrategy.FILE_REPRESENTATION

    override fun displayName(): String? {
        if (loadStrategy == LoadStrategy.FILE_URL) return uri.lastPathSegment
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
            }
        }.getOrNull()
    }

    override fun open(): InputStream =
        resolver.openInputStream(uri) ?: throw FileNotFoundException("provider returned no stream")
}
