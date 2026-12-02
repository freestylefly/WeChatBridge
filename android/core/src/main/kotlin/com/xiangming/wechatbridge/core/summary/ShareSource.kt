package com.xiangming.wechatbridge.core.summary

import java.net.URI

/**
 * Which app a batch came from. Extrapolated from the shared URL domain or content.
 */
object ShareSource {
    const val WECHAT = "微信"
    const val WEB = "网页"
    const val TEXT = "文字"
    const val IMAGES = "图片"
    const val FILES = "文件"

    private val apps = listOf(
        "mp.weixin.qq.com" to WECHAT, "weixin.qq.com" to WECHAT,
        "x.com" to "X", "twitter.com" to "X", "t.co" to "X",
        "douyin.com" to "抖音", "iesdouyin.com" to "抖音",
        "xiaohongshu.com" to "小红书", "xhslink.com" to "小红书",
        "bilibili.com" to "哔哩哔哩", "b23.tv" to "哔哩哔哩",
        "zhihu.com" to "知乎",
        "weibo.com" to "微博", "weibo.cn" to "微博",
        "kuaishou.com" to "快手", "chenzhongtech.com" to "快手",
        "toutiao.com" to "今日头条",
        "youtube.com" to "YouTube", "youtu.be" to "YouTube",
        "github.com" to "GitHub",
        "instagram.com" to "Instagram",
        "threads.net" to "Threads", "threads.com" to "Threads",
        "reddit.com" to "Reddit",
        "feishu.cn" to "飞书", "larksuite.com" to "飞书",
        "yuque.com" to "语雀",
        "jike.city" to "即刻", "okjike.com" to "即刻",
        "douban.com" to "豆瓣",
        "apple.com" to "Apple",
    )

    fun app(url: String): String? {
        val host = hostOf(url)?.lowercase() ?: return null
        return apps.firstOrNull { host == it.first || host.endsWith("." + it.first) }?.second
    }

    fun displayHost(url: String): String? {
        val host = hostOf(url) ?: return null
        return if (host.startsWith("www.")) host.substring(4) else host
    }

    private fun hostOf(url: String): String? {
        return try {
            val uri = URI(url)
            uri.host ?: if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                url.substringAfter("://").substringBefore('/').substringBefore(':')
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
