package com.xiangming.wechatbridge.ui.relay

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.collection.BatchCollection
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ReceiveFailure
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

/** iOS `RelayFilter`: 全部 / 未投递 / 收集中. */
enum class RelayFilter { ALL, UNDELIVERED, COLLECTING }

/** One open collection as the list shows it. */
data class CollectionCardModel(
    val collection: BatchCollection,
    /** Batches still in the relay, oldest first. */
    val batchIds: List<UUID>,
    /** iOS: summed from the parsed batches; 「约」 because overlaps are only removed on merge. */
    val messageCount: Int,
    val lastStart: Instant?,
    val lastEnd: Instant?,
)

data class RelayUiState(
    val filter: RelayFilter = RelayFilter.ALL,
    /** 实时搜索词；空白时不过滤。按批次标题、聊天预览文本、来源名匹配。 */
    val query: String = "",
    /** Entries that pass [filter] and [query], newest first. */
    val entries: List<RelayEntry> = emptyList(),
    /** Entries in the relay regardless of the filter. */
    val totalCount: Int = 0,
    val collections: List<CollectionCardModel> = emptyList(),
    val selection: Set<UUID> = emptySet(),
    val importing: Boolean = false,
) {
    /** Selection mode is on exactly while something is selected. */
    val selecting: Boolean get() = selection.isNotEmpty()
    val isEmpty: Boolean get() = totalCount == 0 && collections.isEmpty()
}

/** One-shot things the screen turns into a Snackbar. */
sealed interface RelayEvent {
    data class Deleted(val count: Int) : RelayEvent
    data class Imported(val itemCount: Int) : RelayEvent
    data class ImportFailed(val failure: ReceiveFailure) : RelayEvent
    data object ClipboardEmpty : RelayEvent
    data class Error(val message: String?) : RelayEvent
}

/**
 * State for the relay list. The data lives in [RelayStore]; this adds the
 * filter, the multi-selection and the import actions.
 *
 * [importScope] should outlive the screen (the app scope): an import that is
 * cancelled half way would discard the batch.
 */
class RelayViewModel(
    private val store: RelayStore,
    private val importer: UriImporter,
    private val importScope: CoroutineScope,
) : ViewModel() {
    private val filter = MutableStateFlow(RelayFilter.ALL)
    private val query = MutableStateFlow("")
    private val selection = MutableStateFlow<Set<UUID>>(emptySet())
    private val imports = MutableStateFlow(0)
    private val channel = Channel<RelayEvent>(Channel.BUFFERED)

    val events: Flow<RelayEvent> = channel.receiveAsFlow()

    /** The store, the filter and the search term, folded into one input. */
    private data class RelayInputs(
        val entries: List<RelayEntry>,
        val collections: List<BatchCollection>,
        val filter: RelayFilter,
        val selection: Set<UUID>,
        val importing: Boolean,
    )

    val state: StateFlow<RelayUiState> = combine(
        combine(
            store.entries,
            store.collections,
            filter,
            selection,
            imports,
        ) { entries, collections, filter, selection, imports ->
            RelayInputs(entries, collections, filter, selection, imports > 0)
        },
        query,
    ) { inputs, query ->
        buildRelayState(
            entries = inputs.entries,
            collections = inputs.collections,
            filter = inputs.filter,
            selection = inputs.selection,
            importing = inputs.importing,
            query = query,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RelayUiState())

    init {
        viewModelScope.launch {
            store.lastError.filterNotNull().collect { error ->
                channel.trySend(RelayEvent.Error(error.localizedMessage))
                store.clearError()
            }
        }
    }

    fun setFilter(value: RelayFilter) {
        filter.value = value
        selection.value = emptySet()
    }

    /** 实时搜索：每次输入都会重新过滤，与当前筛选叠加生效。 */
    fun setQuery(value: String) {
        query.value = value
    }

    fun toggle(id: UUID) {
        selection.update { if (id in it) it - id else it + id }
    }

    fun selectAll() {
        selection.value = state.value.entries.mapTo(mutableSetOf()) { it.id }
    }

    fun clearSelection() {
        selection.value = emptySet()
    }

    /** Hides the selection for the undo window, then the store deletes it. */
    fun deleteSelected() {
        val ids = state.value.selection
        if (ids.isEmpty()) return
        store.delete(ids)
        selection.value = emptySet()
        channel.trySend(RelayEvent.Deleted(store.pendingDeletion.value.size))
    }

    fun undoDelete() = store.undoDeletion()

    /** The selection as ids for `onDeliver`, oldest batch first (the order a merge reads in); clears the selection. */
    fun takeSelectionForDelivery(): List<String> {
        val ids = state.value.selection.toList()
        selection.value = emptySet()
        return orderedIds(store.entries(ids))
    }

    fun importFiles(items: List<ShareItem>) {
        if (items.isEmpty()) return
        launchImport(items)
    }

    /** 「从剪贴板收入」: plain text, saved as one `.txt` like a text share. */
    fun importText(text: String?) {
        if (text.isNullOrBlank()) {
            channel.trySend(RelayEvent.ClipboardEmpty)
            return
        }
        launchImport(listOf(ShareItem.Text(text)))
    }

    private fun launchImport(items: List<ShareItem>) {
        importScope.launch {
            imports.update { it + 1 }
            try {
                when (val outcome = importer.import(items, collect = false)) {
                    is ImportOutcome.Saved -> {
                        store.refresh()
                        channel.trySend(RelayEvent.Imported(outcome.items.size))
                    }
                    is ImportOutcome.Failed -> channel.trySend(RelayEvent.ImportFailed(outcome.failure))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                channel.trySend(RelayEvent.ImportFailed(ReceiveFailure.StorageFailed))
            } finally {
                imports.update { it - 1 }
            }
        }
    }

    companion object {
        /** Oldest first, as a merged delivery reads. */
        internal fun orderedIds(entries: List<RelayEntry>): List<String> =
            entries.sortedBy { it.batch.createdAt }.map { it.id.toString() }
    }
}

/** Pure, so the filter rules are testable without Android. */
internal fun buildRelayState(
    entries: List<RelayEntry>,
    collections: List<BatchCollection>,
    filter: RelayFilter,
    selection: Set<UUID>,
    importing: Boolean,
    query: String = "",
): RelayUiState {
    val visible = when (filter) {
        RelayFilter.ALL -> entries
        RelayFilter.UNDELIVERED -> entries.filter { !it.isDelivered }
        RelayFilter.COLLECTING -> entries.filter { it.isCollecting }
    }.filter { it.matchesQuery(query) }
    val byId = entries.associateBy { it.id }
    // Collections gather batches, not delivered ones: they have no place in 「未投递」.
    val cards = if (filter == RelayFilter.UNDELIVERED) {
        emptyList()
    } else {
        collections.mapNotNull { collection ->
            val members = collection.batchIDs.mapNotNull(byId::get).sortedBy { it.batch.createdAt }
            if (members.isEmpty()) return@mapNotNull null
            val last = members.last().summary
            CollectionCardModel(
                collection = collection,
                batchIds = members.map { it.id },
                messageCount = members.sumOf { it.summary?.messageCount ?: 0 },
                lastStart = last?.start,
                lastEnd = last?.end,
            )
        }.filter { it.collection.name.matchesQuery(query) }
    }
    return RelayUiState(
        filter = filter,
        query = query,
        entries = visible,
        totalCount = entries.size,
        collections = cards,
        selection = selection.filterTo(mutableSetOf()) { it in byId },
        importing = importing,
    )
}

/**
 * 一条记录是否匹配搜索词：标题（缺省时用首个文件名）、聊天预览文本、来源名，
 * 大小写不敏感；空白搜索词一律通过（RelayScreen 的实时搜索）。
 */
internal fun RelayEntry.matchesQuery(query: String): Boolean {
    val text = query.trim()
    if (text.isEmpty()) return true
    val title = summary?.title ?: batch.items.firstOrNull()?.displayName
    if (title?.contains(text, ignoreCase = true) == true) return true
    if (summary?.source?.contains(text, ignoreCase = true) == true) return true
    return summary?.preview?.any { it.contains(text, ignoreCase = true) } == true
}

/** 收集卡按名字匹配同一套搜索词；空白搜索词一律通过。 */
internal fun String.matchesQuery(query: String): Boolean {
    val text = query.trim()
    if (text.isEmpty()) return true
    return contains(text, ignoreCase = true)
}
