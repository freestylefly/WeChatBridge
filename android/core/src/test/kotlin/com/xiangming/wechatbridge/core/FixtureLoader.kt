package com.xiangming.wechatbridge.core

import java.io.File

object FixtureLoader {
    fun file(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    fun bytes(name: String): ByteArray = file(name).readBytes()

    fun android(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate1 = File(dir, "core/src/test/resources/android-fixtures/$name")
            if (candidate1.isFile) return candidate1
            val candidate2 = File(dir, "android/core/src/test/resources/android-fixtures/$name")
            if (candidate2.isFile) return candidate2
            val candidate3 = File(dir, "src/test/resources/android-fixtures/$name")
            if (candidate3.isFile) return candidate3
            dir = dir.parentFile
        }
        error("android fixture $name not found above ${File("").absolutePath}")
    }
}
