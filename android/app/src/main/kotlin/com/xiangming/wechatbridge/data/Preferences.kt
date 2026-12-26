package com.xiangming.wechatbridge.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import androidx.datastore.preferences.core.Preferences as StoredPreferences

/**
 * What the user chooses, in DataStore Preferences. Port of the target, history
 * and onboarding half of iOS `Preferences`; the key names are the iOS
 * `UserDefaults` keys, so a future export reads the same on both. Scenes and
 * group memory live in their own JSON files (android-plan §3.3), not here.
 *
 * Every value is a [Flow]; setters suspend until DataStore has written.
 */
class Preferences(private val store: DataStore<StoredPreferences>) {
    /** Everything at once, for screens that need a consistent view. */
    data class Snapshot(
        val targetOrder: List<String> = emptyList(),
        val hiddenTargets: Set<String> = emptySet(),
        /** Target id → [DeliveryFormat.rawValue]. */
        val formatOverrides: Map<String, String> = emptyMap(),
        val lastTarget: String? = null,
        /** 0 keeps everything (「从不」). */
        val retentionDays: Int = DEFAULT_RETENTION_DAYS,
        val onboardingDone: Boolean = false,
    ) {
        /** The configured targets after order, visibility and format choices, last-used first. */
        fun targets(profiles: List<TargetProfile> = BuiltInTargets.all): List<TargetProfile> =
            TargetProfile.arranged(profiles, targetOrder, hiddenTargets, formatOverrides, lastTarget)
    }

    val snapshot: Flow<Snapshot> = store.data.map(::decode).distinctUntilChanged()

    val targetOrder: Flow<List<String>> = field { it.targetOrder }
    val hiddenTargets: Flow<Set<String>> = field { it.hiddenTargets }
    val formatOverrides: Flow<Map<String, String>> = field { it.formatOverrides }
    val lastTarget: Flow<String?> = field { it.lastTarget }
    val retentionDays: Flow<Int> = field { it.retentionDays }
    val onboardingDone: Flow<Boolean> = field { it.onboardingDone }

    fun targets(profiles: List<TargetProfile> = BuiltInTargets.all): Flow<List<TargetProfile>> =
        snapshot.map { it.targets(profiles) }.distinctUntilChanged()

    suspend fun current(): Snapshot = snapshot.first()

    suspend fun setTargetOrder(ids: List<String>) {
        store.edit { it[Key.TARGET_ORDER] = encodeList(ids) }
    }

    suspend fun setHiddenTargets(ids: Set<String>) {
        store.edit { it[Key.HIDDEN_TARGETS] = ids }
    }

    suspend fun setHidden(id: String, hidden: Boolean) {
        store.edit {
            val current = it[Key.HIDDEN_TARGETS].orEmpty()
            it[Key.HIDDEN_TARGETS] = if (hidden) current + id else current - id
        }
    }

    /** `null` drops the override and the target's own default applies again. */
    suspend fun setFormatOverride(id: String, format: DeliveryFormat?) {
        store.edit {
            val current = decodeMap(it[Key.FORMAT_OVERRIDES])
            val next = if (format == null) current - id else current + (id to format.rawValue)
            it[Key.FORMAT_OVERRIDES] = encodeMap(next)
        }
    }

    suspend fun setLastTarget(id: String?) {
        store.edit { if (id == null) it.remove(Key.LAST_TARGET) else it[Key.LAST_TARGET] = id }
    }

    /** Negative values are stored as 0 (keep everything). */
    suspend fun setRetentionDays(days: Int) {
        store.edit { it[Key.RETENTION_DAYS] = days.coerceAtLeast(0) }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        store.edit { it[Key.ONBOARDING_DONE] = done }
    }

    private fun <T> field(pick: (Snapshot) -> T): Flow<T> = snapshot.map(pick).distinctUntilChanged()

    private fun decode(stored: StoredPreferences) = Snapshot(
        targetOrder = decodeList(stored[Key.TARGET_ORDER]),
        hiddenTargets = stored[Key.HIDDEN_TARGETS].orEmpty(),
        formatOverrides = decodeMap(stored[Key.FORMAT_OVERRIDES]),
        lastTarget = stored[Key.LAST_TARGET],
        retentionDays = stored[Key.RETENTION_DAYS] ?: DEFAULT_RETENTION_DAYS,
        onboardingDone = stored[Key.ONBOARDING_DONE] ?: false,
    )

    /** iOS `Preferences.Key` names. Order and overrides are JSON strings (DataStore has no list/map type). */
    object Key {
        val TARGET_ORDER = stringPreferencesKey("com.xiangming.wechatbridge.ios.targetOrder")
        val HIDDEN_TARGETS = stringSetPreferencesKey("com.xiangming.wechatbridge.ios.hiddenTargets")
        val FORMAT_OVERRIDES = stringPreferencesKey("com.xiangming.wechatbridge.ios.targetFormatOverrides")
        val LAST_TARGET = stringPreferencesKey("com.xiangming.wechatbridge.ios.lastTarget")
        val RETENTION_DAYS = intPreferencesKey("com.xiangming.wechatbridge.historyRetentionDays")
        val ONBOARDING_DONE = booleanPreferencesKey("com.xiangming.wechatbridge.ios.onboardingDone")
    }

    companion object {
        /** iOS `Preferences.defaultRetentionDays`. */
        const val DEFAULT_RETENTION_DAYS = 7
        const val FILE_NAME = "preferences"

        /** One instance per process: DataStore refuses two stores on the same file. */
        fun create(
            context: Context,
            scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
        ): Preferences = create(scope) { context.applicationContext.preferencesDataStoreFile(FILE_NAME) }

        fun create(scope: CoroutineScope, file: () -> File): Preferences =
            Preferences(PreferenceDataStoreFactory.create(scope = scope, produceFile = file))

        // An unreadable value reads as the default rather than failing the whole snapshot.
        private fun decodeList(raw: String?): List<String> = raw?.let {
            runCatching { Json.parseToJsonElement(it).jsonArray.mapNotNull { e -> e.jsonPrimitive.contentOrNull } }
                .getOrNull()
        } ?: emptyList()

        private fun decodeMap(raw: String?): Map<String, String> = raw?.let {
            runCatching {
                Json.parseToJsonElement(it).jsonObject.mapNotNull { (k, v) -> v.jsonPrimitive.contentOrNull?.let { k to it } }
                    .toMap()
            }.getOrNull()
        } ?: emptyMap()

        private fun encodeList(ids: List<String>): String = JsonArray(ids.map(::JsonPrimitive)).toString()

        private fun encodeMap(map: Map<String, String>): String =
            JsonObject(map.mapValues { JsonPrimitive(it.value) }).toString()
    }
}
