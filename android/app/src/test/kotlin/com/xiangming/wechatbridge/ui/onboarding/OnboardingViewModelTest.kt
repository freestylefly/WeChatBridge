package com.xiangming.wechatbridge.ui.onboarding

import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.data.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class OnboardingViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class FakeVault(var chosen: String? = null, var refuse: Boolean = false) : OnboardingVault {
        override fun chosenName(): String? = chosen

        override fun grant(tree: Uri): String? {
            if (refuse) return null
            chosen = tree.lastPathSegment.orEmpty()
            return chosen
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
        vault: FakeVault = FakeVault(),
        block: suspend (OnboardingViewModel, Preferences) -> T,
    ): T = runBlocking {
        val job = Job()
        var vm: OnboardingViewModel? = null
        try {
            val prefs = Preferences.create(CoroutineScope(Dispatchers.IO + job)) { File(temp.root, "p.preferences_pb") }
            vm = OnboardingViewModel(prefs, vault, Dispatchers.Unconfined)
            withTimeout(20_000) { block(vm, prefs) }
        } finally {
            vm?.viewModelScope?.coroutineContext?.get(Job)?.cancelAndJoin()
            job.cancel()
            job.join()
        }
    }

    @Test
    fun finishMarksOnboardingDoneThenCallsBack() {
        withVm { vm, prefs ->
            assertFalse(prefs.current().onboardingDone)
            var doneWhenCalled: Boolean? = null
            vm.finish { doneWhenCalled = runBlocking { prefs.current().onboardingDone } }.join()
            assertTrue(prefs.current().onboardingDone)
            assertEquals(true, doneWhenCalled)
        }
    }

    @Test
    fun skipAlsoMarksOnboardingDone() {
        withVm { vm, prefs ->
            var called = false
            vm.skip { called = true }.join()
            assertTrue(prefs.current().onboardingDone)
            assertTrue(called)
        }
    }

    @Test
    fun stepsStartAtFirstAndStopAtBothEnds() {
        withVm { vm, _ ->
            assertEquals(0, vm.state.value.step)
            assertTrue(vm.state.value.isFirst)
            vm.back()
            assertEquals(0, vm.state.value.step)

            vm.next()
            assertEquals(1, vm.state.value.step)
            vm.next()
            assertEquals(2, vm.state.value.step)
            assertTrue(vm.state.value.isLast)
            vm.next()
            assertEquals(2, vm.state.value.step)

            vm.back()
            assertEquals(1, vm.state.value.step)
            assertFalse(vm.state.value.isFirst)
            assertFalse(vm.state.value.isLast)
        }
    }

    @Test
    fun goToIsClampedIntoRange() {
        withVm { vm, _ ->
            vm.goTo(99)
            assertEquals(OnboardingViewModel.STEP_COUNT - 1, vm.state.value.step)
            vm.goTo(-5)
            assertEquals(0, vm.state.value.step)
        }
    }

    @Test
    fun existingVaultShowsAsChosen() {
        withVm(FakeVault(chosen = "Notes")) { vm, _ ->
            assertEquals("Notes", vm.state.value.vaultName)
        }
    }

    @Test
    fun pickingVaultShowsItsNameAndBackingOutChangesNothing() {
        withVm { vm, _ ->
            assertNull(vm.state.value.vaultName)
            assertNull(vm.onVaultPicked(null))
            assertNull(vm.state.value.vaultName)

            vm.onVaultPicked(Uri.parse("content://tree/Vault"))?.join()
            assertEquals("Vault", vm.state.value.vaultName)
            assertFalse(vm.state.value.vaultFailed)
        }
    }

    @Test
    fun refusedVaultKeepsPreviousChoiceAndFlagsFailure() {
        val vault = FakeVault(chosen = "Old")
        withVm(vault) { vm, _ ->
            vault.refuse = true
            vm.onVaultPicked(Uri.parse("content://tree/New"))?.join()
            assertEquals("Old", vm.state.value.vaultName)
            assertTrue(vm.state.value.vaultFailed)

            vault.refuse = false
            vm.onVaultPicked(Uri.parse("content://tree/New"))?.join()
            assertEquals("New", vm.state.value.vaultName)
            assertFalse(vm.state.value.vaultFailed)
        }
    }
}
