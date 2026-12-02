package com.xiangming.wechatbridge.core.util

/**
 * 把宿主给出的建议名变成可安全落盘、可展示的文件名（对应 Swift `DisplayName`）。
 *
 * 建议名是宿主提供的文本而不是路径：可能含分隔符、为空、等于 `..`，或超过 255 字节的文件名上限。
 * 存储安全不依赖于此（每个文件都落在自己的 UUID 目录里），但净化后的名字就是用户看到的名字，
 * 所以仍然必须格式良好。
 */
object DisplayName {
    /** 数据本身：与 Swift 一致的兜底文件名基底（跨端互通，不属于 UI 文案）。 */
    const val FALLBACK_BASE_NAME = "共享文件"

    private const val DEFAULT_BYTE_LIMIT = 200

    fun sanitize(raw: String?, fallbackExtension: String? = null): String {
        var name = Text.lastPathComponent(raw ?: "")

        val builder = StringBuilder(name.length)
        var i = 0
        while (i < name.length) {
            val cp = name.codePointAt(i)
            i += Character.charCount(cp)
            when {
                // Finder 会把存储的 ":" 渲染成 "/"，使名字看起来像一条路径。
                cp == '/'.code || cp == ':'.code || cp == 0 -> builder.append('-')
                // 控制字符（包括宿主可能夹带的换行）不该出现在列表里展示的文件名中。
                Character.getType(cp) == Character.CONTROL.toInt() -> builder.append(' ')
                else -> builder.appendCodePoint(cp)
            }
        }
        name = Text.trimmed(builder.toString())

        // "." 与 ".." 是目录项，前导点会让文件在 Finder 里隐藏——都不是分享者想要的。
        if (name.isEmpty() || name == "." || name == ".." || name.startsWith(".")) {
            name = FALLBACK_BASE_NAME + name
        }

        if (Text.pathExtension(name).isEmpty() && !fallbackExtension.isNullOrEmpty()) {
            name = "$name.$fallbackExtension"
        }
        return truncate(name)
    }

    /**
     * 子文件夹路径：每一级单独按名字净化，再用 "/" 拼回，让 「参考/微信流」 这样的多级值保留层级。
     * 空输入或没有可用层级时返回 ""。
     */
    fun subfolderPath(raw: String?): String =
        (raw ?: "")
            .split('/')
            .filter { it.isNotEmpty() }
            .map { sanitize(it) }
            .filter { it.isNotEmpty() }
            .joinToString("/")

    /** 保留扩展名：260 个汉字的名字被粗暴截断后会变成没有扩展名、任何 App 都打不开的文件。 */
    internal fun truncate(name: String, limit: Int = DEFAULT_BYTE_LIMIT): String {
        if (Text.utf8Length(name) <= limit) return name
        val ext = Text.pathExtension(name)
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        val base = Text.graphemes(Text.deletingPathExtension(name)).toMutableList()
        val budget = maxOf(1, limit - Text.utf8Length(suffix))
        var bytes = base.sumOf { Text.utf8Length(it) }
        while (bytes > budget && base.isNotEmpty()) {
            bytes -= Text.utf8Length(base.removeAt(base.lastIndex))
        }
        val joined = if (base.isEmpty()) FALLBACK_BASE_NAME else base.joinToString("")
        return joined + suffix
    }
}
