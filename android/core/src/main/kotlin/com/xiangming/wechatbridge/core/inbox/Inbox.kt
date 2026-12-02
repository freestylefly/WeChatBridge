package com.xiangming.wechatbridge.core.inbox

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant

/**
 * The inbox on disk (android-plan §3.3).
 *
 * ```text
 * <filesDir>/inbox/
 *   staging/<batch-id>/          ← only the receiver writes here
 *     items/<item-id>/<display name>
 *     manifest.json
 *   ready/<batch-id>/            ← the app reads, annotates and deletes
 *     items/<item-id>/<display name>
 *     manifest.json
 *     state.json
 *     diagnostics.json
 *   diagnostics/                 ← redacted import records (owned by :core/util)
 * ```
 *
 * A batch becomes visible by a single same-volume `rename(2)` from `staging`
 * to `ready`, so a share interrupted at any point leaves debris in `staging`
 * and nothing half-formed in front of the user.
 *
 * [root] is supplied by the caller (`File(context.filesDir, "inbox")`); there
 * is no App Group and no shared-directory fallback on Android.
 */
data class Inbox(val root: File) {
    val staging: File get() = File(root, STAGING_DIRECTORY_NAME)
    val ready: File get() = File(root, READY_DIRECTORY_NAME)
    val diagnostics: File get() = File(root, DIAGNOSTICS_DIRECTORY_NAME)

    @Throws(IOException::class)
    fun prepareDirectories() {
        for (directory in listOf(staging, ready, diagnostics)) {
            Files.createDirectories(directory.toPath())
        }
    }

    /**
     * Removes staging directories that no live receiver can still be filling.
     *
     * Age is measured from the newest modification time anywhere in the tree,
     * not from the directory itself: a 1 GB copy touches only the file being
     * written, and pruning by the parent's timestamp would delete a share that
     * is still in progress. Returns how many were removed.
     */
    fun pruneStaging(
        olderThan: Duration = DEFAULT_STAGING_LIFETIME,
        now: Instant = Instant.now(),
    ): Int {
        var removed = 0
        for (candidate in InboxFiles.children(staging)) {
            val newest = InboxFiles.newestModificationTime(candidate) ?: Instant.MIN
            if (Duration.between(newest, now) <= olderThan) continue
            if (runCatching { InboxFiles.removeTree(candidate) }.isSuccess) removed++
        }
        return removed
    }

    companion object {
        const val STAGING_DIRECTORY_NAME = "staging"
        const val READY_DIRECTORY_NAME = "ready"
        const val DIAGNOSTICS_DIRECTORY_NAME = "diagnostics"

        /** No receiver is still writing a share this old. */
        val DEFAULT_STAGING_LIFETIME: Duration = Duration.ofMinutes(30)
    }
}
