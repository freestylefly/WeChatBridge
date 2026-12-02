package com.xiangming.wechatbridge.ui.deliver

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.xiangming.wechatbridge.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** 文件夹矢量图标（圆润线框质感，供文件夹目标与保存路径卡共用）。 */
internal val FolderIcon: ImageVector by lazy {
    ImageVector.Builder("Folder", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            addPathNodes("M3,7 A2,2 0 0 1 5,5 H9.2 L11.2,7.2 H19 A2,2 0 0 1 21,9.2 V17 A2,2 0 0 1 19,19 H5 A2,2 0 0 1 3,17 Z"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.9f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/** 「其他应用」干净矢量图标（系统外发分享语义）。 */
internal val OtherAppIcon: ImageVector by lazy {
    ImageVector.Builder("OtherApp", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            addPathNodes("M12,3 V14 M8,7 L12,3 L16,7"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .addPath(
            addPathNodes("M5,12 V18 A2,2 0 0 0 7,20 H17 A2,2 0 0 0 19,18 V12"),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()
}

/**
 * 第一层：内置高清官方 PNG。没有内置 PNG 的目标返回 null，由第二层（系统真实图标）或第三层（首字徽章）兜底。
 */
internal fun logoResource(logo: String?): Int? = when (logo) {
    "logo_chatgpt" -> R.drawable.logo_chatgpt
    "logo_claude" -> R.drawable.logo_claude
    "logo_doubao" -> R.drawable.logo_doubao
    "logo_qwen" -> R.drawable.logo_qwen
    "logo_obsidian" -> R.drawable.logo_obsidian
    "logo_workbuddy" -> R.drawable.logo_workbuddy
    else -> null
}

/**
 * 内存图标缓存：避免滚动/重绘时重复向 PackageManager 解码 Drawable。
 * 用包装类区分「未查过」与「查过但不存在」。
 */
internal object AppIconCache {
    private class Entry(val bitmap: ImageBitmap?)

    private val cache = ConcurrentHashMap<String, Entry>()

    fun peek(packageNames: List<String>): ImageBitmap? {
        for (pkg in packageNames) {
            val entry = cache[pkg] ?: continue
            if (entry.bitmap != null) return entry.bitmap
        }
        return null
    }

    fun isResolved(packageNames: List<String>): Boolean =
        packageNames.isNotEmpty() && packageNames.all { cache.containsKey(it) }

    fun loadBlocking(context: Context, packageNames: List<String>, sizePx: Int): ImageBitmap? {
        val pm = context.applicationContext.packageManager
        for (pkg in packageNames) {
            cache[pkg]?.let { cached ->
                if (cached.bitmap != null) return cached.bitmap
                continue
            }
            val bitmap = runCatching {
                val drawable = pm.getApplicationIcon(pkg)
                drawable.toBitmap(width = sizePx, height = sizePx, config = Bitmap.Config.ARGB_8888)
                    .asImageBitmap()
            }.getOrNull()
            cache[pkg] = Entry(bitmap)
            if (bitmap != null) return bitmap
        }
        return null
    }
}

/**
 * 第二层：后台从 PackageManager 加载已安装应用的真实系统图标并内存缓存。
 */
@Composable
internal fun rememberAppIcon(
    packageNames: List<String>,
    enabled: Boolean,
): ImageBitmap? {
    val context = LocalContext.current
    val density = LocalDensity.current
    val sizePx = remember(density) { with(density) { 44.dp.roundToPx().coerceAtLeast(96) } }
    val key = remember(packageNames) { packageNames.joinToString("|") }

    var icon by remember(key, enabled) {
        mutableStateOf(if (enabled) AppIconCache.peek(packageNames) else null)
    }

    LaunchedEffect(key, enabled, sizePx) {
        if (!enabled || packageNames.isEmpty()) {
            icon = null
            return@LaunchedEffect
        }
        if (icon != null || AppIconCache.isResolved(packageNames)) return@LaunchedEffect
        icon = withContext(Dispatchers.IO) {
            AppIconCache.loadBlocking(context, packageNames, sizePx)
        }
    }

    return icon
}

/** 第三层兜底：克制的首字徽章字符（英文取首字母大写，中文取首字）。 */
internal fun monogramChar(name: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "?"
    val first = trimmed.first()
    return if (first in 'a'..'z') first.uppercase() else first.toString()
}

internal data class MonogramStyle(val background: Color, val foreground: Color)

private val LightMonogramPalette = listOf(
    MonogramStyle(Color(0xFFEBF3FF), Color(0xFF2563EB)),
    MonogramStyle(Color(0xFFECFDF3), Color(0xFF059669)),
    MonogramStyle(Color(0xFFF3EEFF), Color(0xFF7C3AED)),
    MonogramStyle(Color(0xFFFFF4E5), Color(0xFFD97706)),
    MonogramStyle(Color(0xFFEEF2F6), Color(0xFF475569)),
    MonogramStyle(Color(0xFFFCEEF5), Color(0xFFDB2777)),
)

private val DarkMonogramPalette = listOf(
    MonogramStyle(Color(0xFF1A2840), Color(0xFF93C5FD)),
    MonogramStyle(Color(0xFF142F24), Color(0xFF6EE7B7)),
    MonogramStyle(Color(0xFF271F3D), Color(0xFFC4B5FD)),
    MonogramStyle(Color(0xFF332615), Color(0xFFFCD34D)),
    MonogramStyle(Color(0xFF252A30), Color(0xFFCBD5E1)),
    MonogramStyle(Color(0xFF351D2B), Color(0xFFF9A8D4)),
)

/** 按目标 id 稳定映射低饱和度克制徽章配色。 */
internal fun monogramStyle(id: String, isDark: Boolean): MonogramStyle {
    val palette = if (isDark) DarkMonogramPalette else LightMonogramPalette
    val index = when (id) {
        "gemini" -> 0
        "yuanbao" -> 1
        "deepseek" -> 0
        "lark" -> 1
        "yuque" -> 1
        "minotes" -> 3
        else -> abs(id.hashCode()) % palette.size
    }
    return palette[index]
}
