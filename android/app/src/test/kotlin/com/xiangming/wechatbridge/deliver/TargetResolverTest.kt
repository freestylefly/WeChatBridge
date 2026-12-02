package com.xiangming.wechatbridge.deliver

import android.app.Application
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.MimeKind
import com.xiangming.wechatbridge.core.deliver.SendAction
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TargetResolverTest {
    private lateinit var app: Application
    private lateinit var resolver: TargetResolver

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        resolver = TargetResolver(app)
    }

    private fun install(pkg: String, activity: String, action: String, vararg mimes: String) {
        val spm = shadowOf(app.packageManager)
        val component = ComponentName(pkg, activity)
        spm.addActivityIfNotPresent(component)
        spm.addIntentFilterForActivity(
            component,
            IntentFilter(action).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                mimes.forEach { addDataType(it) }
            },
        )
    }

    @Test
    fun builtInTargetResolvesItsDeclaredActivity() {
        val chatgpt = BuiltInTargets.byId("chatgpt")!!
        assertEquals(Resolution.NotInstalled(listOf("com.openai.chatgpt")), resolver.resolve(chatgpt))
        install("com.openai.chatgpt", "com.openai.chatgpt.MainActivity", Intent.ACTION_SEND, "*/*")
        assertEquals(
            Resolution.Installed("com.openai.chatgpt", "com.openai.chatgpt.MainActivity", declaredActivityFound = true),
            resolver.resolve(chatgpt),
        )
    }

    @Test
    fun renamedActivityFallsBackToWhateverThePackageDeclares() {
        install("com.anthropic.claude", "com.anthropic.claude.share.ShareActivity", Intent.ACTION_SEND, "text/plain")
        val result = resolver.resolve(BuiltInTargets.byId("claude")!!)
        assertEquals(Resolution.Installed("com.anthropic.claude", "com.anthropic.claude.share.ShareActivity", false), result)
    }

    @Test
    fun chooserAndWritersAreNotApps() {
        assertEquals(Resolution.NotAnApp, resolver.resolve(BuiltInTargets.byId("other")!!))
        assertEquals(Resolution.NotAnApp, resolver.resolve(BuiltInTargets.byId("folder")!!))
        assertEquals(Resolution.NotAnApp, resolver.resolve(BuiltInTargets.byId("obsidian")!!))
    }

    @Test
    fun customSpecProbesEveryActionAndMime() {
        install("org.localsend", "org.localsend.Share", Intent.ACTION_SEND, "*/*")
        install("org.localsend", "org.localsend.Share", Intent.ACTION_SEND_MULTIPLE, "*/*")
        val spec = resolver.customSpec("org.localsend")!!
        assertEquals(SendAction.entries.size * MimeKind.entries.size, spec.receivers.size)
        assertTrue(spec.receivers.all { it.activity == "org.localsend.Share" })
        val profile = TargetProfile.custom(spec)
        assertEquals("custom:org.localsend", profile.id)
        assertEquals(DeliveryFormat.ARCHIVE, profile.format)
        assertEquals("org.localsend.Share", profile.sendActivity)

        install("com.example.pics", "com.example.pics.In", Intent.ACTION_SEND, "image/*")
        val pics = resolver.customSpec("com.example.pics")!!
        assertEquals(listOf(SendAction.SEND to MimeKind.IMAGE), pics.receivers.map { it.action to it.mime })

        assertNull(resolver.customSpec("com.example.absent"))
    }

    @Test
    fun shareableAppsListsEachReceivingPackageOnceAndNotOurselves() {
        install("org.localsend", "org.localsend.Share", Intent.ACTION_SEND, "*/*")
        install("org.localsend", "org.localsend.Share", Intent.ACTION_SEND_MULTIPLE, "*/*")
        install("com.example.pics", "com.example.pics.In", Intent.ACTION_SEND_MULTIPLE, "image/*")
        install(app.packageName, "${app.packageName}.receive.SaveAlias", Intent.ACTION_SEND, "*/*")
        val packages = resolver.shareableApps().map { it.packageName }
        assertEquals(setOf("org.localsend", "com.example.pics"), packages.toSet())
        assertEquals(packages.size, packages.toSet().size)
        assertFalse(resolver.isInstalled("com.example.absent"))
    }

    @Test
    fun promptGoesToTheClipboard() {
        val clipboard = PromptClipboard(app)
        assertEquals(PromptClipboard.Result.NothingToCopy, clipboard.copy("  "))
        assertEquals(PromptClipboard.Result.Copied(systemConfirms = true), clipboard.copy("请总结这段群聊"))
        val manager = app.getSystemService(ClipboardManager::class.java)
        assertEquals("请总结这段群聊", manager.primaryClip!!.getItemAt(0).text)
    }

    @Test
    @Config(sdk = [32])
    fun belowAndroid13WeConfirmTheCopyOurselves() {
        assertEquals(PromptClipboard.Result.Copied(systemConfirms = false), PromptClipboard(app).copy("p"))
    }
}
