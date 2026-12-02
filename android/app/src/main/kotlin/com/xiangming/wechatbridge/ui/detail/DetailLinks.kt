package com.xiangming.wechatbridge.ui.detail

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import com.xiangming.wechatbridge.deliver.ShareFileProvider
import java.io.File
import java.net.URI

/** 链接与外部打开：链接只放行 http/https；文件先复制到投递目录，再经 FileProvider 交出去。 */
object DetailLinks {
    private val URL_PATTERN = Regex("https?://[-a-zA-Z0-9+&@#/%?=~_|!:,.;]*[-a-zA-Z0-9+&@#/%=~_|]")

    /** 只有 http / https（不分大小写）且有主机名的才算可打开的链接。 */
    fun isOpenableUrl(url: String): Boolean {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
    }

    /** 文字里 http(s) 链接的位置（用于让正文里的链接可点）。 */
    fun linkRanges(text: String): List<IntRange> = URL_PATTERN.findAll(text).map { it.range }.toList()

    /** 返回是否成功交给了系统；非 http/https 一律不开。 */
    fun openUrl(context: Context, url: String): Boolean {
        if (!isOpenableUrl(url)) return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())).addCategory(Intent.CATEGORY_BROWSABLE)
        return start(context, intent)
    }

    /** 阻塞 I/O（复制文件），在后台线程调用；返回 null 表示没法交出去。 */
    fun viewIntent(context: Context, file: File, name: String, batchKey: String): Intent? {
        if (!file.isFile) return null
        return runCatching {
            val dir = File(ShareFileProvider.deliveriesDir(context), "view-$batchKey").apply { mkdirs() }
            val leaf = File(name).name.ifEmpty { file.name }
            val copy = File(dir, leaf)
            if (!copy.isFile || copy.length() != file.length()) file.copyTo(copy, overwrite = true)
            val extension = leaf.substringAfterLast('.', "").lowercase()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "*/*"
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(ShareFileProvider.uriFor(context, copy, leaf), mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.getOrNull()
    }

    fun start(context: Context, intent: Intent): Boolean {
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}

/** 图片在气泡里的显示尺寸（dp）：框在 220×260 内，不放大超过原始像素。读不出尺寸时给 64×64 的占位。 */
fun displaySizeDp(widthPx: Int, heightPx: Int, density: Float): Pair<Float, Float> {
    if (widthPx <= 0 || heightPx <= 0 || density <= 0f) return 64f to 64f
    val width = widthPx / density
    val height = heightPx / density
    val scale = minOf(220f / width, 260f / height, 1f)
    return (width * scale).coerceAtLeast(64f) to (height * scale).coerceAtLeast(64f)
}
