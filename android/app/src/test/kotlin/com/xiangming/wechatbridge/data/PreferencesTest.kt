package com.xiangming.wechatbridge.data

import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.AppContainer
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.summary.RelayFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PreferencesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun <T> withPreferences(file: File, block: suspend (Preferences) -> T): T = runBlocking {
        val job = Job()
        try {
            block(Preferences.create(CoroutineScope(Dispatchers.IO + job)) { file })
        } finally {
            job.cancel()
            job.join()
        }
    }

    @Test
    fun defaultsMatchIos() {
        val file = File(temp.root, "p.preferences_pb")
        val snapshot = withPreferences(file) { it.current() }
        assertEquals(Preferences.Snapshot(), snapshot)
        assertEquals(7, snapshot.retentionDays)
        assertFalse(snapshot.onboardingDone)
        assertNull(snapshot.lastTarget)
    }

    @Test
    fun everyValueRoundTripsAcrossInstances() {
        val file = File(temp.root, "p.preferences_pb")
        val first = BuiltInTargets.all[0].id
        val second = BuiltInTargets.all[1].id
        withPreferences(file) { prefs ->
            prefs.setTargetOrder(listOf(second, first))
            prefs.setHidden(first, true)
            prefs.setHidden("custom:x", true)
            prefs.setHidden("custom:x", false)
            prefs.setFormatOverride(second, DeliveryFormat.TRANSCRIPT_ONLY)
            prefs.setFormatOverride(first, DeliveryFormat.ARCHIVE)
            prefs.setFormatOverride(first, null)
            prefs.setLastTarget(second)
            prefs.setRetentionDays(30)
            prefs.setOnboardingDone(true)
        }

        // A fresh DataStore on the same file: what a new process reads.
        withPreferences(file) { prefs ->
            assertEquals(listOf(second, first), prefs.targetOrder.first())
            assertEquals(setOf(first), prefs.hiddenTargets.first())
            assertEquals(mapOf(second to "transcriptOnly"), prefs.formatOverrides.first())
            assertEquals(second, prefs.lastTarget.first())
            assertEquals(30, prefs.retentionDays.first())
            assertTrue(prefs.onboardingDone.first())

            val targets = prefs.targets().first()
            assertEquals(second, targets.first().id)
            assertTrue(targets.none { it.id == first })
            assertEquals(DeliveryFormat.TRANSCRIPT_ONLY, targets.first().formats.first())

            prefs.setLastTarget(null)
            prefs.setRetentionDays(-3)
            assertNull(prefs.lastTarget.first())
            assertEquals(0, prefs.retentionDays.first())
        }
    }

    @Test
    fun containerWiresTheDataLayer() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val container = AppContainer(context)
        assertEquals(File(context.filesDir, "inbox"), container.relayStore.inbox.root)
        assertEquals(container.inbox, container.relayStore.inbox)
        assertEquals(File(context.cacheDir, "Relay"), RelayFiles.root)
        runBlocking {
            container.preferences.setRetentionDays(3)
            assertEquals(3, container.preferences.retentionDays.first())
        }
    }
}
