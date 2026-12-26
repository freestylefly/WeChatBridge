package com.xiangming.wechatbridge.ui.scenes

import android.content.ContentResolver
import android.net.Uri
import java.io.FileNotFoundException

/** 场景 JSON 经 SAF 读写（调用方放在 IO 线程）。 */
internal object SceneFiles {
    fun readText(resolver: ContentResolver, uri: Uri): String {
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() } ?: throw FileNotFoundException(uri.toString())
        return bytes.toString(Charsets.UTF_8)
    }

    fun writeText(resolver: ContentResolver, uri: Uri, text: String) {
        // "wt"：覆盖写入，选了已有文件时不会留下旧内容的尾巴。
        val stream = resolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException(uri.toString())
        stream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }
}
