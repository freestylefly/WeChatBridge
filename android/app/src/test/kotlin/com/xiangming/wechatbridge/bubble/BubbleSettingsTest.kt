package com.xiangming.wechatbridge.bubble

import android.app.Application
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.App
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BubbleSettingsTest {
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences(BubbleSettings.FILE_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        ShadowSettings.setCanDrawOverlays(false)
    }

    @Test
    fun offByDefaultWithTheDefaultPlacement() {
        val settings = BubbleSettings(app)
        assertFalse(settings.isEnabled)
        assertFalse(settings.enabled.value)
        assertTrue(settings.isAutoHideWhenEmpty)
        assertTrue(settings.autoHideWhenEmpty.value)
        assertFalse(settings.isZeroOverlayMode)
        assertFalse(settings.zeroOverlayMode.value)
        assertEquals(BubblePlacement.DEFAULT, settings.placement)
    }

    @Test
    fun autoHideAndZeroOverlayPersistAcrossInstances() {
        val settings = BubbleSettings(app)
        settings.setAutoHideWhenEmpty(false)
        settings.setZeroOverlayMode(true)
        assertFalse(settings.autoHideWhenEmpty.value)
        assertTrue(settings.zeroOverlayMode.value)

        val reread = BubbleSettings(app)
        assertFalse(reread.isAutoHideWhenEmpty)
        assertTrue(reread.isZeroOverlayMode)
    }

    @Test
    fun switchAndPlacementPersistAcrossInstances() {
        val settings = BubbleSettings(app)
        settings.setEnabled(true)
        settings.placement = BubblePlacement(BubbleEdge.LEFT, 0.25f)
        assertTrue(settings.enabled.value)

        val reread = BubbleSettings(app)
        assertTrue(reread.isEnabled)
        assertEquals(BubblePlacement(BubbleEdge.LEFT, 0.25f), reread.placement)

        reread.setEnabled(false)
        assertFalse(BubbleSettings(app).isEnabled)
    }

    @Test
    fun outOfRangeStoredValuesReadSafely() {
        app.getSharedPreferences(BubbleSettings.FILE_NAME, Context.MODE_PRIVATE).edit()
            .putString(BubbleSettings.KEY_EDGE, "middle")
            .putFloat(BubbleSettings.KEY_Y, 7f)
            .commit()
        val placement = BubbleSettings(app).placement
        assertEquals(BubblePlacement.DEFAULT.edge, placement.edge)
        assertEquals(1f, placement.yFraction, 0.0001f)
    }

    @Test
    fun permissionPageTargetsThisPackage() {
        val intent = OverlayPermission.settingsIntent(app)
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, intent.action)
        assertEquals("package:" + app.packageName, intent.dataString)
    }

    @Test
    fun overlayPermissionFeedsTheDecision() {
        assertFalse(OverlayPermission.canDraw(app))
        assertEquals(BubbleToggle.Action.REQUEST_PERMISSION, BubbleToggle.onSwitch(true, OverlayPermission.canDraw(app)))
        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(OverlayPermission.canDraw(app))
        assertEquals(BubbleToggle.Action.ENABLE, BubbleToggle.onSwitch(true, OverlayPermission.canDraw(app)))
    }

    @Test
    fun syncStartsTheServiceOnlyWhenOnAndPermitted() {
        val settings = (app as App).container.bubbleSettings
        val shadow = shadowOf(app)
        while (shadow.nextStartedService != null) Unit

        settings.setEnabled(true)
        assertFalse(BubbleService.sync(app))
        assertEquals(null, shadow.nextStartedService)

        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(BubbleService.sync(app))
        val started: Intent? = shadow.nextStartedService
        assertEquals(BubbleService::class.java.name, started?.component?.className)

        settings.setEnabled(false)
        assertFalse(BubbleService.sync(app))
        assertEquals(BubbleService::class.java.name, shadow.nextStoppedService?.component?.className)
    }

    @Test
    fun openPanelStartsServiceWithActionOnlyWhenPermitted() {
        val shadow = shadowOf(app)
        while (shadow.nextStartedService != null) Unit

        assertFalse(BubbleService.openPanel(app))
        assertEquals(null, shadow.nextStartedService)

        ShadowSettings.setCanDrawOverlays(true)
        assertTrue(BubbleService.openPanel(app))
        val started: Intent? = shadow.nextStartedService
        assertEquals(BubbleService::class.java.name, started?.component?.className)
        assertEquals(BubbleService.ACTION_OPEN_PANEL, started?.action)
    }
}
