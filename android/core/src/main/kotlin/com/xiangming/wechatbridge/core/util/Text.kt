package com.xiangming.wechatbridge.core.util

import java.text.BreakIterator
import java.util.Locale

/** 小工具共用的文本辅助函数，对齐 Swift `String` / `Foundation` 的语义（字素簇、空白集合、路径扩展名）。 */
internal object Text {
    /** Swift `CharacterSet.whitespacesAndNewlines`：Zs 类 + 制表符 + 各种换行。 */
    fun isSwiftWhitespace(codePoint: Int): Boolean =
        Character.getType(codePoint) == Character.SPACE_SEPARATOR.toInt() ||
            codePoint in 0x09..0x0D || codePoint == 0x85 || codePoint == 0x2028 || codePoint == 0x2029

    /** Swift `trimmingCharacters(in: .whitespacesAndNewlines)`。 */
    fun trimmed(value: String): String {
        var start = 0
        var end = value.length
        while (start < end) {
            val cp = value.codePointAt(start)
            if (!isSwiftWhitespace(cp)) break
            start += Character.charCount(cp)
        }
        while (end > start) {
            val cp = value.codePointBefore(end)
            if (!isSwiftWhitespace(cp)) break
            end -= Character.charCount(cp)
        }
        return value.substring(start, end)
    }

    /** 与 Swift `Character` 对应的扩展字素簇切分（`String.count` / `prefix` / `suffix` / `removeLast` 的单位）。 */
    fun graphemes(value: String): List<String> {
        if (value.isEmpty()) return emptyList()
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(value)
        val result = ArrayList<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            result.add(value.substring(start, end))
            start = end
            end = iterator.next()
        }
        return result
    }

    fun utf8Length(value: String): Int {
        var count = 0
        var i = 0
        while (i < value.length) {
            val cp = value.codePointAt(i)
            count += when {
                cp < 0x80 -> 1
                cp < 0x800 -> 2
                cp < 0x10000 -> 3
                else -> 4
            }
            i += Character.charCount(cp)
        }
        return count
    }

    /** `NSString.pathExtension`：最后一个 "." 之后的部分；以 "." 开头的隐藏文件名或结尾的 "." 没有扩展名。 */
    fun pathExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) "" else name.substring(dot + 1)
    }

    /** `NSString.deletingPathExtension`。 */
    fun deletingPathExtension(name: String): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0 || dot == name.length - 1) name else name.substring(0, dot)
    }

    /** `NSString.lastPathComponent`：忽略末尾的 "/"，全是 "/" 时返回 "/"。 */
    fun lastPathComponent(path: String): String {
        if (path.isEmpty()) return ""
        val stripped = path.trimEnd('/')
        if (stripped.isEmpty()) return "/"
        return stripped.substringAfterLast('/')
    }
}
