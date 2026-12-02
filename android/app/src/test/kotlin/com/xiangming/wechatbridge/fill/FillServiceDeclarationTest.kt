package com.xiangming.wechatbridge.fill

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import android.provider.Settings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FillServiceDeclarationTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val component get() = ComponentName(app, FillAccessibilityService::class.java)

    @Test
    fun serviceIsProtectedByTheBindPermissionAndPointsAtItsConfig() {
        val info = app.packageManager.getServiceInfo(component, PackageManager.GET_META_DATA)
        assertEquals(Manifest.permission.BIND_ACCESSIBILITY_SERVICE, info.permission)
        assertEquals(R.xml.fill_accessibility, info.metaData.getInt("android.accessibilityservice"))
        val found = app.packageManager.queryIntentServices(
            Intent("android.accessibilityservice.AccessibilityService").setPackage(app.packageName),
            0,
        )
        assertTrue(found.any { it.serviceInfo.name == FillAccessibilityService::class.java.name })
    }

    @Test
    fun configRetrievesWindowsListensToFocusOnlyAndAllowsAnyApp() {
        val parser = app.resources.getXml(R.xml.fill_accessibility)
        while (parser.next() != XmlPullParser.START_TAG) Unit
        assertEquals("accessibility-service", parser.name)
        assertTrue(parser.getAttributeBooleanValue(NS, "canRetrieveWindowContent", false))
        val flags = parser.getAttributeIntValue(NS, "accessibilityFlags", 0)
        assertNotEquals(0, flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
        assertEquals(AccessibilityEvent.TYPE_VIEW_FOCUSED, parser.getAttributeIntValue(NS, "accessibilityEventTypes", 0))
        assertNull(parser.getAttributeValue(NS, "packageNames"))
        val description = parser.getAttributeResourceValue(NS, "description", 0)
        assertEquals(R.string.fill_service_description, description)
        assertTrue(parser.getAttributeIntValue(NS, "notificationTimeout", 0) in 1..500)
    }

    @Test
    fun stateFollowsTheSecureSetting() {
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, null)
        assertFalse(FillAccess.isEnabled(app))
        assertEquals(FillAccess.State.OFF, FillAccess.state(app))
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, component.flattenToShortString())
        assertTrue(FillAccess.isEnabled(app))
        // Not bound in a unit test: on in settings, but not running.
        assertEquals(FillAccess.State.NOT_RUNNING, FillAccess.state(app))
    }

    @Test
    fun everyOutcomeHasAToast() {
        FillOutcome.entries.forEach { assertTrue(app.getString(FillMessages.toast(it)).isNotBlank()) }
    }

    private companion object {
        const val NS = "http://schemas.android.com/apk/res/android"
    }
}
