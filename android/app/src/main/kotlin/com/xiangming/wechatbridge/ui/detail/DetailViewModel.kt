package com.xiangming.wechatbridge.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.data.RelayEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * 详情页状态：从 `RelayStore.entries` 里按 [batchId] 找到批次，首次进入在 IO 线程解压并解析。
 *
 * - 同一个批次只加载一次（摘要稍后算出来、列表刷新都不会重载）；
 * - 批次从列表里消失（删除）并且 [missingGraceMillis] 内没有回来，才显示「已删除」，
 *   避免 store 尚未加载完时闪一下。
 */
class DetailViewModel(
    batchId: String,
    entries: Flow<List<RelayEntry>>,
    private val loader: DetailLoader = DetailLoader(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val missingGraceMillis: Long = MISSING_GRACE_MILLIS,
) : ViewModel() {
    private val id: UUID? = runCatching { UUID.fromString(batchId) }.getOrNull()

    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    private var loadedId: UUID? = null
    private var loadJob: Job? = null
    private var missingJob: Job? = null

    init {
        viewModelScope.launch {
            entries.map { list -> id?.let { wanted -> list.firstOrNull { it.id == wanted } } }
                .collect { entry -> onEntry(entry) }
        }
    }

    private fun onEntry(entry: RelayEntry?) {
        missingJob?.cancel()
        if (entry == null) {
            loadJob?.cancel()
            loadJob = null
            loadedId = null
            missingJob = viewModelScope.launch {
                delay(missingGraceMillis)
                _state.value = DetailUiState(title = null, content = DetailContent.Missing)
            }
            return
        }
        _state.update { it.copy(title = entry.summary?.title, source = entry.summary?.source) }
        if (loadedId == entry.id) return
        loadedId = entry.id
        _state.update { it.copy(content = DetailContent.Loading) }
        loadJob = viewModelScope.launch {
            val content = try {
                withContext(ioDispatcher) { loader.load(entry) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DetailContent.Files(
                    files = entry.batch.items.map { DetailFile(it.displayName, it.byteCount, it.file) },
                    error = e.message ?: e.toString(),
                )
            }
            _state.update { it.copy(content = content) }
        }
    }

    companion object {
        const val MISSING_GRACE_MILLIS = 400L
    }
}
