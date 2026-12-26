package com.xiangming.wechatbridge.ui.onboarding

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.saf.TreeStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Obsidian vault the guide offers to pick; production is [TreeStoreVault]. */
interface OnboardingVault {
    /** Display name of the vault already chosen; null when none (or it is no longer usable). */
    fun chosenName(): String?

    /** Keeps [tree] as the vault. Returns its display name (empty when unknown) or null when refused. */
    fun grant(tree: Uri): String?
}

class TreeStoreVault(private val treeStore: TreeStore) : OnboardingVault {
    override fun chosenName(): String? =
        if (treeStore.status(TargetKind.VAULT) == TreeStatus.GRANTED) {
            treeStore.folderName(TargetKind.VAULT).orEmpty()
        } else {
            null
        }

    override fun grant(tree: Uri): String? {
        if (treeStore.grant(TargetKind.VAULT, tree) != TreeStatus.GRANTED) return null
        return treeStore.folderName(TargetKind.VAULT) ?: tree.lastPathSegment.orEmpty()
    }
}

data class OnboardingUiState(
    val step: Int = 0,
    /** Chosen vault's display name; empty string = chosen but unnamed; null = none. */
    val vaultName: String? = null,
    /** The last pick was refused; cleared by the next pick. */
    val vaultFailed: Boolean = false,
) {
    val isFirst: Boolean get() = step == 0
    val isLast: Boolean get() = step == OnboardingViewModel.STEP_COUNT - 1
}

/**
 * Three steps: how to reach 微信流 from WeChat, notifications, an optional vault.
 * Finishing and skipping both record `onboardingDone`, so the guide does not
 * return on the next launch; Settings can reopen it on demand.
 */
class OnboardingViewModel(
    private val preferences: Preferences,
    private val vault: OnboardingVault,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val name = withContext(io) { runCatching { vault.chosenName() }.getOrNull() }
            _state.update { it.copy(vaultName = name) }
        }
    }

    fun next() {
        _state.update { it.copy(step = (it.step + 1).coerceAtMost(STEP_COUNT - 1)) }
    }

    fun back() {
        _state.update { it.copy(step = (it.step - 1).coerceAtLeast(0)) }
    }

    fun goTo(step: Int) {
        _state.update { it.copy(step = step.coerceIn(0, STEP_COUNT - 1)) }
    }

    /** The `OpenDocumentTree` result; null when the user backed out. */
    fun onVaultPicked(tree: Uri?): Job? {
        if (tree == null) return null
        return viewModelScope.launch {
            val name = withContext(io) { runCatching { vault.grant(tree) }.getOrNull() }
            _state.update {
                if (name != null) it.copy(vaultName = name, vaultFailed = false) else it.copy(vaultFailed = true)
            }
        }
    }

    fun finish(onDone: () -> Unit = {}): Job = markDone(onDone)

    fun skip(onDone: () -> Unit = {}): Job = markDone(onDone)

    // Never trap the user in the guide: if the write fails, still let them out.
    private fun markDone(onDone: () -> Unit): Job = viewModelScope.launch {
        try {
            preferences.setOnboardingDone(true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        onDone()
    }

    companion object {
        const val STEP_COUNT = 3
    }
}
