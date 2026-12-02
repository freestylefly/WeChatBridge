package com.xiangming.wechatbridge.ui.settings

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.saf.FakeTreeHost
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.saf.TreeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var app: Application
    private val host = FakeTreeHost()
    private val vaultUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AVault")

    /** 内存里的入口别名状态，用来在不依赖 Robolectric 包管理器时测「最后一个不能关」。 */
    private class FakeEntries(var save: Boolean = true, var collect: Boolean = true) : EntryComponents {
        override fun isEnabled(entry: ShareEntry) = if (entry == ShareEntry.SAVE) save else collect
        override fun setEnabled(entry: ShareEntry, enabled: Boolean) {
            if (entry == ShareEntry.SAVE) save = enabled else collect = enabled
        }
    }

    private val info = AppInfo("1.2.3", 45, "14", 34, "Test Device")

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        app = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun <T> withVm(
        entries: EntryComponents = PackageEntryComponents(app),
        records: File = File(temp.root, "diagnostics"),
        block: suspend (SettingsViewModel, Preferences, TreeStore) -> T,
    ): T = runBlocking {
        val job = Job()
        var vm: SettingsViewModel? = null
        try {
            val prefs = Preferences.create(CoroutineScope(Dispatchers.IO + job)) { File(temp.root, "p.preferences_pb") }
            val trees = TreeStore(app.getSharedPreferences("settings-test-${System.nanoTime()}", Context.MODE_PRIVATE), host)
            vm = SettingsViewModel(prefs, trees, entries, records, info, Dispatchers.IO, { Instant.parse("2026-01-01T00:00:00Z") })
            withTimeout(20_000) {
                vm.state.first { it.loaded }
                block(vm, prefs, trees)
            }
        } finally {
            vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            job.cancel()
            job.join()
        }
    }

    private fun state(alias: ShareEntry): Int =
        app.packageManager.getComponentEnabledSetting(ComponentName(app.packageName, alias.className))

    @Test
    fun retentionDaysPersists() {
        withVm { vm, prefs, _ ->
            assertEquals(Preferences.DEFAULT_RETENTION_DAYS, vm.state.first().retentionDays)
            vm.setRetentionDays(30)
            assertEquals(30, vm.state.first { it.retentionDays == 30 }.retentionDays)
            assertEquals(30, prefs.retentionDays.first())

            vm.setRetentionDays(0) // 从不
            vm.state.first { it.retentionDays == 0 }
            assertEquals(0, prefs.current().retentionDays)
        }
    }

    @Test
    fun disablingSaveEntryDisablesTheAlias() {
        withVm { vm, _, _ ->
            assertTrue(vm.state.value.saveEntryEnabled)
            assertTrue(vm.setEntryEnabled(ShareEntry.SAVE, false))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state(ShareEntry.SAVE))
            assertFalse(vm.state.value.saveEntryEnabled)
            assertTrue(vm.state.value.collectEntryEnabled)

            assertTrue(vm.setEntryEnabled(ShareEntry.SAVE, true))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, state(ShareEntry.SAVE))
            assertTrue(vm.state.value.saveEntryEnabled)
        }
    }

    @Test
    fun theTwoEntriesCannotBothBeOff() {
        withVm { vm, _, _ ->
            assertTrue(vm.setEntryEnabled(ShareEntry.SAVE, false))
            assertTrue(vm.state.value.isLastEntry(ShareEntry.COLLECT))

            assertFalse(vm.setEntryEnabled(ShareEntry.COLLECT, false))
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state(ShareEntry.SAVE))
            assertTrue(vm.state.value.collectEntryEnabled)
            assertEquals(SettingsMessage.LAST_ENTRY, vm.state.value.message)
            assertNotDisabled(ShareEntry.COLLECT)

            vm.consumeMessage()
            assertEquals(null, vm.state.value.message)
        }
    }

    private fun assertNotDisabled(entry: ShareEntry) {
        assertFalse(state(entry) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
    }

    @Test
    fun lastEntryGuardAlsoHoldsForTheOtherDirection() {
        val entries = FakeEntries(save = true, collect = false)
        withVm(entries = entries) { vm, _, _ ->
            assertTrue(vm.state.value.isLastEntry(ShareEntry.SAVE))
            assertFalse(vm.setEntryEnabled(ShareEntry.SAVE, false))
            assertTrue(entries.save)
        }
    }

    @Test
    fun grantingAFolderShowsItsNameAndClearingForgetsIt() {
        withVm { vm, _, trees ->
            assertEquals(TreeStatus.NOT_CHOSEN, vm.state.value.vault.status)

            vm.pickTree(TargetKind.VAULT, vaultUri)
            val granted = vm.state.first { it.vault.status == TreeStatus.GRANTED && it.vault.name != null }.vault
            assertEquals(TreeStatus.GRANTED, granted.status)
            assertEquals(vaultUri, trees.root(TargetKind.VAULT).uri)
            assertEquals(TreeStatus.NOT_CHOSEN, vm.state.value.folder.status)

            vm.setSubfolder(TargetKind.VAULT, "笔记")
            assertEquals("笔记", vm.state.value.vault.subfolder)

            vm.clearTree(TargetKind.VAULT)
            vm.state.first { it.vault.status == TreeStatus.NOT_CHOSEN }
            assertTrue(vaultUri in host.released)
        }
    }

    @Test
    fun refusedGrantReportsAMessage() {
        host.refuse = true
        withVm { vm, _, _ ->
            vm.pickTree(TargetKind.FOLDER, vaultUri)
            assertEquals(SettingsMessage.FOLDER_REFUSED, vm.state.first { it.message != null }.message)
            assertEquals(TreeStatus.NOT_CHOSEN, vm.state.value.folder.status)
        }
    }

    @Test
    fun revokedGrantShowsAsLostAfterRefresh() {
        withVm { vm, _, trees ->
            trees.grant(TargetKind.FOLDER, vaultUri)
            vm.refresh()
            vm.state.first { it.folder.status == TreeStatus.GRANTED }
            host.revoke(vaultUri)
            vm.refresh()
            vm.state.first { it.folder.status == TreeStatus.LOST }
        }
    }

    @Test
    fun diagnosticsReportHasHeaderAndRecords() {
        val records = File(temp.root, "diagnostics").also { it.mkdirs() }
        File(records, "ok-AAA.json").writeText("{\"succeeded\":true}")
        File(records, ".hidden.tmp").writeText("skip me")
        withVm(records = records) { vm, _, _ ->
            val out = ByteArrayOutputStream()
            vm.exportDiagnostics { out }
            assertEquals(SettingsMessage.EXPORT_OK, vm.state.first { it.message != null }.message)
            val text = out.toString(Charsets.UTF_8)
            assertTrue(text.contains("version: 1.2.3 (45)"))
            assertTrue(text.contains("retentionDays: 7"))
            assertTrue(text.contains("--- ok-AAA.json ---"))
            assertTrue(text.contains("{\"succeeded\":true}"))
            assertFalse(text.contains("skip me"))
        }
    }

    @Test
    fun exportFailureWhenNoStream() {
        withVm { vm, _, _ ->
            vm.exportDiagnostics { null }
            assertEquals(SettingsMessage.EXPORT_FAILED, vm.state.first { it.message != null }.message)
        }
    }
}
