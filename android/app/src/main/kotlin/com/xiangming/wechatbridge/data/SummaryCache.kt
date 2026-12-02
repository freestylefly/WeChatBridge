package com.xiangming.wechatbridge.data

import com.xiangming.wechatbridge.core.inbox.ReadyBatch
import com.xiangming.wechatbridge.core.summary.RelaySummary
import java.io.File

/**
 * Card summaries, cached beside each batch as `relay-cache.json` exactly as on
 * iOS (`RelaySummary.cached(in:)` / `store(in:)`), so the file follows the
 * batch: deleting or pruning a batch takes its cache with it, and nothing
 * under `cacheDir` can go stale. A thin seam over [RelaySummary] so
 * [RelayStore] has one place to read, build and write summaries.
 */
class SummaryCache {
    /** The stored summary, or null when missing, unreadable or of another schema version. */
    fun cached(batch: ReadyBatch): RelaySummary? = RelaySummary.cached(batch.directory)

    /** Parses the batch (reads whole archives: call off the main thread). Does not store. */
    fun make(batch: ReadyBatch): RelaySummary = RelaySummary.make(batch)

    /**
     * Best effort: a refused write only costs a re-parse next launch. Never
     * recreates a batch directory that has gone in the meantime.
     */
    fun store(summary: RelaySummary, batch: ReadyBatch): Boolean {
        if (!batch.directory.isDirectory) return false
        return runCatching { summary.store(batch.directory) }.isSuccess
    }

    fun invalidate(batch: ReadyBatch) {
        File(batch.directory, RelaySummary.CACHE_FILE_NAME).delete()
    }
}
