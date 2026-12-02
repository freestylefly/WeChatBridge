package com.xiangming.wechatbridge.core.summary

import java.util.regex.Pattern

/**
 * Extracts links from plain text.
 */
object PlainLinks {
    private val URL_PATTERN = Pattern.compile("https?://[-a-zA-Z0-9+&@#/%?=~_|!:,.;]*[-a-zA-Z0-9+&@#/%=~_|]")

    fun extract(text: String): List<String> {
        val matcher = URL_PATTERN.matcher(text)
        val list = mutableListOf<String>()
        while (matcher.find()) {
            list.add(matcher.group())
        }
        return list
    }
}
