package com.xiangming.wechatbridge.core.summary

import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.inbox.ReadyItem
import com.xiangming.wechatbridge.core.inbox.ShareAction
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.UUID

/**
 * Builds [ReadyBatch] instances from committed fixture ZIPs, each in its
 * own temporary batch directory, the way [InboxReader] would hand them out.
 */
class FixtureBatches {
    val root: File = Files.createTempDirectory("FixtureBatches-").toFile()

    fun tearDown() {
        root.deleteRecursively()
    }

    fun batch(vararg names: String, chatName: String? = null): ReadyBatch {
        val id = UUID.randomUUID()
        val directory = File(root, id.toString().uppercase())
        val files = File(directory, "files")
        files.mkdirs()
        val items = names.map { name ->
            val destination = File(files, name)
            fixtureFile(name).copyTo(destination, overwrite = true)
            ReadyItem(
                id = UUID.randomUUID(),
                batchId = id,
                displayName = name,
                file = destination,
                byteCount = destination.length(),
                contentType = "public.zip-archive",
                createdAt = Instant.now(),
                action = ShareAction.COLLECT,
            )
        }
        return ReadyBatch(
            id = id,
            directory = directory,
            createdAt = Instant.now(),
            action = ShareAction.COLLECT,
            items = items,
            outcome = null,
            chatName = chatName,
            isFirstSeen = false,
        )
    }

    companion object {
        fun fixtureFile(name: String): File {
            var dir: File? = File("").absoluteFile
            while (dir != null) {
                val candidate = File(dir, "ios/Tests/Fixtures/$name")
                if (candidate.isFile) return candidate
                dir = dir.parentFile
            }
            error("fixture $name not found above ${File("").absolutePath}")
        }
    }
}
