package com.xiangming.wechatbridge.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.CustomTargetSpec
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.deliver.Resolution
import com.xiangming.wechatbridge.deliver.ShareableApp
import com.xiangming.wechatbridge.deliver.TargetResolver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** What the targets page needs from the package manager; a fake in tests. */
interface TargetCatalog {
    /** Where [profile] stands on this device. */
    fun resolution(profile: TargetProfile): Resolution

    /** Installed apps that take shares, for the "add app" list. */
    fun shareableApps(): List<ShareableApp>

    /** The probe [TargetProfile.custom] needs; null when [packageName] is not installed. */
    fun customSpec(packageName: String): CustomTargetSpec?
}

class ResolverTargetCatalog(private val resolver: TargetResolver) : TargetCatalog {
    override fun resolution(profile: TargetProfile): Resolution = resolver.resolve(profile)
    override fun shareableApps(): List<ShareableApp> = resolver.shareableApps()
    override fun customSpec(packageName: String): CustomTargetSpec? = resolver.customSpec(packageName)
}

/** One line of the list. */
data class TargetRow(
    /** Already carries the user's format override. */
    val profile: TargetProfile,
    val hidden: Boolean,
    /** null: not an app (chooser, vault, folder), so "installed" does not apply. */
    val installed: Boolean?,
    /** The format in force: the override, or [defaultFormat]. */
    val format: DeliveryFormat,
    /** What the target uses when the user has not chosen. */
    val defaultFormat: DeliveryFormat,
    /** Empty when the target cannot change format. */
    val formatOptions: List<DeliveryFormat>,
    val isCustom: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
) {
    val id: String get() = profile.id
}

data class AddAppState(
    val loading: Boolean = true,
    val apps: List<ShareableApp> = emptyList(),
    val selected: Set<String> = emptySet(),
)

data class TargetsUiState(
    val loaded: Boolean = false,
    val rows: List<TargetRow> = emptyList(),
    /** Non-null while the "add app" dialog is open. */
    val addApp: AddAppState? = null,
)

/**
 * Order, visibility, per-target default format and user-added apps, all kept in
 * [Preferences]. Preferences has no key for custom targets, so a custom target
 * lives as its `custom:<package>` id in the stored target order and its
 * [CustomTargetSpec] is probed again from the package manager each time; that
 * is also why it resolves again after the app is reinstalled.
 */
class TargetsViewModel(
    private val preferences: Preferences,
    private val catalog: TargetCatalog,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val addApp = MutableStateFlow<AddAppState?>(null)
    private val writes = Mutex()

    val state: StateFlow<TargetsUiState> = combine(
        preferences.snapshot.map { TargetsUiState(loaded = true, rows = rows(it)) }.flowOn(workDispatcher),
        addApp,
    ) { base, add -> base.copy(addApp = add) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TargetsUiState())

    fun setHidden(id: String, hidden: Boolean): Job = viewModelScope.launch {
        preferences.setHidden(id, hidden)
    }

    /** [format] equal to the target's own default drops the override. */
    fun setFormat(id: String, format: DeliveryFormat): Job = viewModelScope.launch {
        val raw = withContext(workDispatcher) { universe(preferences.current()) }.firstOrNull { it.id == id }
        if (raw == null || !raw.canChangeFormat || !format.usesIntent) return@launch
        preferences.setFormatOverride(id, format.takeIf { it != raw.format })
    }

    fun moveUp(id: String): Job = move(id, -1)

    fun moveDown(id: String): Job = move(id, 1)

    private fun move(id: String, delta: Int): Job = viewModelScope.launch {
        writes.withLock {
            val snapshot = preferences.current()
            val ids = withContext(workDispatcher) { arrangedIds(snapshot) }.toMutableList()
            val from = ids.indexOf(id)
            val to = from + delta
            if (from < 0 || to !in ids.indices) return@withLock
            ids.add(to, ids.removeAt(from))
            preferences.setTargetOrder(ids + snapshot.targetOrder.filter { it !in ids })
        }
    }

    /** Drops a user-added app together with its hidden flag and format override. */
    fun removeCustom(id: String): Job = viewModelScope.launch {
        if (!id.startsWith(TargetProfile.CUSTOM_PREFIX)) return@launch
        writes.withLock {
            val snapshot = preferences.current()
            preferences.setTargetOrder(snapshot.targetOrder.filter { it != id })
            preferences.setHidden(id, false)
            preferences.setFormatOverride(id, null)
        }
    }

    fun openAddApp(): Job {
        addApp.value = AddAppState()
        return viewModelScope.launch {
            val known = withContext(workDispatcher) { universe(preferences.current()) }
                .flatMap { it.packageNames }.toSet()
            val apps = withContext(workDispatcher) { catalog.shareableApps() }.filter { it.packageName !in known }
            addApp.update { it?.copy(loading = false, apps = apps) }
        }
    }

    fun toggleApp(packageName: String) {
        addApp.update { s ->
            s?.copy(selected = if (packageName in s.selected) s.selected - packageName else s.selected + packageName)
        }
    }

    fun dismissAddApp() {
        addApp.value = null
    }

    fun confirmAddApp(): Job {
        val picked = addApp.value?.selected.orEmpty().toList()
        addApp.value = null
        return addCustom(picked)
    }

    /** Appends the apps as custom targets, last in the list; one that cannot be probed (not installed) is skipped. */
    fun addCustom(packageNames: List<String>): Job = viewModelScope.launch {
        writes.withLock {
            val snapshot = preferences.current()
            val ids = withContext(workDispatcher) { arrangedIds(snapshot) }
            val added = withContext(workDispatcher) {
                packageNames.distinct()
                    .filter { TargetProfile.customId(it) !in ids }
                    .mapNotNull { pkg -> catalog.customSpec(pkg)?.let { TargetProfile.custom(it).id } }
            }
            if (added.isEmpty()) return@withLock
            preferences.setTargetOrder(ids + added + snapshot.targetOrder.filter { it !in ids && it !in added })
        }
    }

    // ---- derived state, blocking: call on workDispatcher ----

    private fun universe(snapshot: Preferences.Snapshot): List<TargetProfile> =
        BuiltInTargets.all + customProfiles(snapshot.targetOrder, catalog::customSpec)

    /** Every target in the user's order, hidden ones included. */
    private fun arrangedIds(snapshot: Preferences.Snapshot): List<String> =
        TargetProfile.arranged(universe(snapshot), snapshot.targetOrder, emptySet()).map { it.id }

    private fun rows(snapshot: Preferences.Snapshot): List<TargetRow> {
        val profiles = universe(snapshot)
        val arranged = TargetProfile.arranged(profiles, snapshot.targetOrder, emptySet(), snapshot.formatOverrides)
        return arranged.mapIndexed { index, profile ->
            val raw = profiles.first { it.id == profile.id }
            TargetRow(
                profile = profile,
                hidden = profile.id in snapshot.hiddenTargets,
                installed = when (catalog.resolution(raw)) {
                    is Resolution.Installed -> true
                    is Resolution.NotInstalled -> false
                    Resolution.NotAnApp -> null
                },
                format = profile.format,
                defaultFormat = raw.format,
                formatOptions = if (raw.canChangeFormat) INTENT_FORMATS else emptyList(),
                isCustom = raw.kind == TargetKind.CUSTOM_APP,
                canMoveUp = index > 0,
                canMoveDown = index < arranged.lastIndex,
            )
        }
    }

    companion object {
        /** The formats a target can be switched between: the ones that leave through a share Intent. */
        val INTENT_FORMATS: List<DeliveryFormat> = DeliveryFormat.entries.filter { it.usesIntent }

        /**
         * The user-added targets named in the stored target order (`custom:<package>`),
         * probed through [specOf]; packages that are not installed are left out.
         * The delivery panel adds these to [BuiltInTargets.all].
         */
        fun customProfiles(order: List<String>, specOf: (String) -> CustomTargetSpec?): List<TargetProfile> {
            val builtInIds = BuiltInTargets.all.map { it.id }.toSet()
            return order.asSequence()
                .filter { it.startsWith(TargetProfile.CUSTOM_PREFIX) && it !in builtInIds }
                .distinct()
                .mapNotNull { id -> specOf(id.removePrefix(TargetProfile.CUSTOM_PREFIX))?.let(TargetProfile::custom) }
                .toList()
        }
    }
}
