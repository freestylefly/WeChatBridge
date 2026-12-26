package com.xiangming.wechatbridge.ui.settings

import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.CustomTargetSpec
import com.xiangming.wechatbridge.core.deliver.DeclaredReceiver
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.MimeKind
import com.xiangming.wechatbridge.core.deliver.SendAction
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.deliver.Resolution
import com.xiangming.wechatbridge.deliver.ShareableApp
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TargetsViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val localSend = "org.localsend.localsend_app"

    private class FakeCatalog(private val installed: Set<String>) : TargetCatalog {
        override fun resolution(profile: TargetProfile): Resolution = when {
            profile.packageNames.isEmpty() -> Resolution.NotAnApp
            profile.packageNames.any { it in installed } -> Resolution.Installed(profile.packageNames.first(), null, false)
            else -> Resolution.NotInstalled(profile.packageNames)
        }

        override fun shareableApps(): List<ShareableApp> =
            listOf(ShareableApp("com.anthropic.claude", "Claude"), ShareableApp("org.localsend.localsend_app", "LocalSend"))

        override fun customSpec(packageName: String): CustomTargetSpec? =
            if (packageName !in installed) {
                null
            } else {
                CustomTargetSpec(
                    packageName,
                    "LocalSend",
                    listOf(DeclaredReceiver(SendAction.SEND, MimeKind.TEXT, "$packageName.Share")),
                )
            }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun <T> withVm(
        installed: Set<String> = setOf(localSend),
        file: File = File(temp.root, "p.preferences_pb"),
        block: suspend (TargetsViewModel, Preferences) -> T,
    ): T = runBlocking {
        val job = Job()
        var vm: TargetsViewModel? = null
        try {
            val prefs = Preferences.create(CoroutineScope(Dispatchers.IO + job)) { file }
            vm = TargetsViewModel(prefs, FakeCatalog(installed), Dispatchers.IO)
            withTimeout(20_000) { block(vm, prefs) }
        } finally {
            // Stop the view model's own collectors before Main is reset.
            vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            job.cancel()
            job.join()
        }
    }

    private suspend fun TargetsViewModel.rows(until: (List<TargetRow>) -> Boolean = { true }): List<TargetRow> =
        state.first { it.loaded && until(it.rows) }.rows

    private val firstId = BuiltInTargets.all[0].id
    private val secondId = BuiltInTargets.all[1].id

    @Test
    fun listsEveryBuiltInTargetWithInstalledState() {
        withVm(installed = setOf("com.anthropic.claude")) { vm, _ ->
            val rows = vm.rows()
            assertEquals(BuiltInTargets.all.map { it.id }, rows.map { it.id })
            assertEquals(true, rows.first { it.id == "claude" }.installed)
            assertEquals(false, rows.first { it.id == "chatgpt" }.installed)
            assertNull(rows.first { it.id == "folder" }.installed)
            assertFalse(rows.first().canMoveUp)
            assertFalse(rows.last().canMoveDown)
        }
    }

    @Test
    fun hiddenTargetLeavesArrangedResult() {
        withVm { vm, prefs ->
            vm.setHidden(firstId, true).join()
            val arranged = prefs.current().targets()
            assertTrue(arranged.none { it.id == firstId })
            assertEquals(BuiltInTargets.all.size - 1, arranged.size)
            // The page still lists it, switched off.
            assertTrue(vm.rows { r -> r.first { it.id == firstId }.hidden }.any { it.id == firstId })

            vm.setHidden(firstId, false).join()
            assertTrue(prefs.current().targets().any { it.id == firstId })
        }
    }

    @Test
    fun moveUpChangesOrder() {
        withVm { vm, prefs ->
            vm.moveUp(secondId).join()
            val ids = prefs.current().targets().map { it.id }
            assertEquals(secondId, ids[0])
            assertEquals(firstId, ids[1])
            assertEquals(BuiltInTargets.all.size, ids.size)

            vm.moveDown(secondId).join()
            assertEquals(BuiltInTargets.all.map { it.id }, prefs.current().targets().map { it.id })
        }
    }

    @Test
    fun movingTheEdgesDoesNothing() {
        withVm { vm, prefs ->
            vm.moveUp(firstId).join()
            vm.moveDown(BuiltInTargets.all.last().id).join()
            assertEquals(BuiltInTargets.all.map { it.id }, prefs.current().targets().map { it.id })
        }
    }

    @Test
    fun formatOverridePersistsAcrossInstances() {
        val file = File(temp.root, "p.preferences_pb")
        val target = BuiltInTargets.all.first { it.canChangeFormat }
        val chosen = TargetsViewModel.INTENT_FORMATS.first { it != target.format }
        withVm(file = file) { vm, prefs ->
            vm.setFormat(target.id, chosen).join()
            assertEquals(chosen.rawValue, prefs.current().formatOverrides[target.id])
        }
        withVm(file = file) { vm, prefs ->
            val row = vm.rows().first { it.id == target.id }
            assertEquals(chosen, row.format)
            assertEquals(target.format, row.defaultFormat)
            assertEquals(chosen, prefs.current().targets().first { it.id == target.id }.format)
        }
    }

    @Test
    fun choosingTheDefaultFormatDropsTheOverrideAndWritersCannotChange() {
        withVm { vm, prefs ->
            val target = BuiltInTargets.all.first { it.canChangeFormat }
            val other = TargetsViewModel.INTENT_FORMATS.first { it != target.format }
            vm.setFormat(target.id, other).join()
            vm.setFormat(target.id, target.format).join()
            assertNull(prefs.current().formatOverrides[target.id])

            val writer = BuiltInTargets.all.first { it.isWriter }
            vm.setFormat(writer.id, DeliveryFormat.ARCHIVE).join()
            assertNull(prefs.current().formatOverrides[writer.id])
            assertTrue(vm.rows().first { it.id == writer.id }.formatOptions.isEmpty())
            assertEquals(TargetsViewModel.INTENT_FORMATS, vm.rows().first { it.id == target.id }.formatOptions)
        }
    }

    @Test
    fun addedAppBecomesLastCustomTargetAndSurvivesRestart() {
        val file = File(temp.root, "p.preferences_pb")
        val id = TargetProfile.customId(localSend)
        withVm(file = file) { vm, prefs ->
            vm.addCustom(listOf(localSend, "not.installed.app")).join()
            val rows = vm.rows { r -> r.any { it.id == id } }
            assertEquals(id, rows.last().id)
            assertTrue(rows.last().isCustom)
            assertEquals("LocalSend", rows.last().profile.label)
            assertTrue(id in prefs.current().targetOrder)
            assertTrue(prefs.current().targets(BuiltInTargets.all + customProfile()).any { it.id == id })
            assertEquals(BuiltInTargets.all.size + 1, rows.size)
        }
        withVm(file = file) { vm, _ ->
            assertEquals(id, vm.rows { r -> r.any { it.id == id } }.last().id)
        }
    }

    @Test
    fun removingCustomTargetClearsItsSettings() {
        val id = TargetProfile.customId(localSend)
        withVm { vm, prefs ->
            vm.addCustom(listOf(localSend)).join()
            vm.setHidden(id, true).join()
            vm.setFormat(id, DeliveryFormat.INLINE_TEXT).join()
            vm.removeCustom(id).join()
            val snapshot = prefs.current()
            assertFalse(id in snapshot.targetOrder)
            assertFalse(id in snapshot.hiddenTargets)
            assertNull(snapshot.formatOverrides[id])
            assertTrue(vm.rows { r -> r.none { it.id == id } }.none { it.id == id })
            // Built-ins cannot be removed.
            vm.removeCustom(firstId).join()
            assertNotNull(vm.rows().firstOrNull { it.id == firstId })
        }
    }

    @Test
    fun addAppDialogListsOnlyAppsNotYetTargets() {
        withVm { vm, prefs ->
            vm.openAddApp().join()
            var add = vm.state.first { it.addApp?.loading == false }.addApp!!
            assertEquals(listOf(localSend), add.apps.map { it.packageName })
            vm.toggleApp(localSend)
            assertEquals(setOf(localSend), vm.state.first { it.addApp?.selected?.isNotEmpty() == true }.addApp!!.selected)
            vm.confirmAddApp().join()
            assertNull(vm.state.first { it.addApp == null }.addApp)
            assertTrue(TargetProfile.customId(localSend) in prefs.current().targetOrder)

            vm.openAddApp().join()
            add = vm.state.first { it.addApp?.loading == false }.addApp!!
            assertTrue(add.apps.isEmpty())
            vm.dismissAddApp()
        }
    }

    private fun customProfile(): List<TargetProfile> =
        TargetsViewModel.customProfiles(listOf(TargetProfile.customId(localSend))) { FakeCatalog(setOf(localSend)).customSpec(it) }
}
