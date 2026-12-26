package com.xiangming.wechatbridge.ui.collection

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.data.RelayStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/** One row of the batch list: 「第 N 批」 in the order the batches were added. */
data class CollectionBatchRow(
    val id: UUID,
    val number: Int,
    /** Null while the relay has not loaded the batch (or it went missing). */
    val entry: RelayEntry?,
) {
    val summary: RelaySummary? get() = entry?.summary
}

/** Where the next batch starts when the last one hit WeChat's 100-message limit. */
data class NextBatchAnchor(
    val keyword: String,
    val sender: String,
    val date: Instant,
    val text: String,
)

data class CollectionUiState(
    /** Null: no live collection with this id (finished, abandoned, or never loaded). */
    val collection: BatchCollection?,
    val rows: List<CollectionBatchRow> = emptyList(),
    /** Sum of the known counts; null when no batch could be counted. */
    val messageCount: Int? = null,
    /** Time order, what 「完成并投递」 hands over (as `RelayStore.orderedBatchIds`). */
    val orderedIds: List<UUID> = emptyList(),
    val nextAnchor: NextBatchAnchor? = null,
) {
    val canDeliver: Boolean get() = collection != null && orderedIds.isNotEmpty()

    companion object {
        /**
         * A pure projection of the ledger and the relay list. The batch with the
         * latest messages decides the 100-message hint, as iOS `lastBatch`.
         */
        fun build(collectionId: UUID?, collections: List<BatchCollection>, entries: List<RelayEntry>): CollectionUiState {
            val collection = collections.firstOrNull {
                it.id == collectionId && it.status != BatchCollection.Status.DELIVERED
            } ?: return CollectionUiState(collection = null)
            val byId = entries.associateBy { it.id }
            val rows = collection.batchIDs.mapIndexed { index, id -> CollectionBatchRow(id, index + 1, byId[id]) }
            val present = rows.mapNotNull { it.entry }
            val ordered = present.sortedBy { it.summary?.start ?: it.batch.createdAt }
            val counts = present.mapNotNull { it.summary?.messageCount }
            val last = ordered.lastOrNull()?.summary
            val anchor = last?.takeIf { it.hitsForwardLimit }?.let { summary ->
                val keyword = summary.anchor ?: return@let null
                val line = summary.last ?: return@let null
                NextBatchAnchor(keyword, line.sender, line.date, line.text)
            }
            return CollectionUiState(
                collection = collection,
                rows = rows,
                messageCount = if (counts.isEmpty()) null else counts.sum(),
                orderedIds = ordered.map { it.id },
                nextAnchor = anchor,
            )
        }
    }
}

/**
 * The collection detail page (iOS `CollectionDetailView`). Every edit goes
 * through [RelayStore]; [onChanged] keeps the ongoing notification in step.
 */
class CollectionViewModel(
    private val collectionId: UUID?,
    private val store: RelayStore,
    private val onChanged: () -> Unit = {},
) : ViewModel() {
    val state: Flow<CollectionUiState> = combine(store.ledger, store.entries) { ledger, entries ->
        CollectionUiState.build(collectionId, ledger.collections, entries)
    }

    val initial: CollectionUiState
        get() = CollectionUiState.build(collectionId, store.ledger.value.collections, store.entries.value)

    fun remove(batchId: UUID) {
        viewModelScope.launch { removeNow(batchId) }
    }

    /** 「移出本次收集」: the batch leaves the group and stays in the relay. */
    suspend fun removeNow(batchId: UUID) {
        val id = collectionId ?: return
        store.removeFromCollection(batchId, id)
        runCatching(onChanged)
    }

    fun abandon() {
        viewModelScope.launch { abandonNow() }
    }

    /** 「放弃」: drops the group record; its batches stay in the relay. */
    suspend fun abandonNow() {
        val id = collectionId ?: return
        store.forgetCollection(id)
        runCatching(onChanged)
    }

    /** Copying the keyword means more is coming: into this collection (iOS `willContinue`). */
    fun keywordCopied() {
        val id = collectionId ?: return
        viewModelScope.launch {
            store.resumeCollection(id)
            runCatching(onChanged)
        }
    }

    /** What 「完成并投递」 opens the delivery panel with, in merge (time) order. */
    fun deliveryIds(state: CollectionUiState): List<String> = state.orderedIds.map { it.toString().uppercase() }

    companion object {
        fun parseId(raw: String): UUID? = runCatching { UUID.fromString(raw) }.getOrNull()
    }
}
