package com.xiangming.wechatbridge.deliver

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IntentDispatcherTest {
    private lateinit var app: Application
    private lateinit var dispatcher: IntentDispatcher
    private lateinit var dir: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        resetFileProviderCache()
        dispatcher = IntentDispatcher(TargetResolver(app))
        dir = ShareFileProvider.newDeliveryDir(app, "test")
    }

    /**
     * FileProvider caches its roots per authority in a static map; Robolectric
     * gives every test a new data dir in the same class loader, so drop the
     * previous test's roots.
     */
    private fun resetFileProviderCache() {
        val field = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
        field.isAccessible = true
        (field.get(null) as MutableMap<*, *>).clear()
    }

    private fun file(name: String, body: String = "x"): File = File(dir, name).apply { writeText(body) }

    /** Registers [activity] in [pkg] with SEND / SEND_MULTIPLE filters for [mimes]. */
    private fun install(pkg: String, activity: String, vararg mimes: String) {
        val spm = shadowOf(app.packageManager)
        val component = ComponentName(pkg, activity)
        spm.addActivityIfNotPresent(component)
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            val filter = IntentFilter(action).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                mimes.forEach { addDataType(it) }
            }
            spm.addIntentFilterForActivity(component, filter)
        }
    }

    private fun started(): Intent = shadowOf(app).nextStartedActivity

    private fun streams(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        else -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
    }

    private fun clipUris(intent: Intent): List<Uri> {
        val clip = intent.clipData ?: return emptyList()
        return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
    }

    private fun assertGranted(intent: Intent) =
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)

    // MARK: Intent shape

    @Test
    fun singleZipIsSendWithStreamClipDataAndGrant() {
        install("com.example.chat", "com.example.chat.Share", "application/zip")
        val zip = file("聊天记录.zip")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(listOf(OutgoingFile(zip, "application/zip")), text = "请总结"),
            Destination.App(listOf("com.example.chat"), "com.example.chat.Share"),
        )

        assertEquals(DispatchResult.Sent(Route.EXPLICIT, "com.example.chat", "com.example.chat.Share", 1, true), result)
        val intent = started()
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("application/zip", intent.type)
        assertEquals(ComponentName("com.example.chat", "com.example.chat.Share"), intent.component)
        val uris = streams(intent)
        assertEquals(1, uris.size)
        assertEquals("content", uris[0].scheme)
        assertEquals("${app.packageName}.share", uris[0].authority)
        assertEquals(uris, clipUris(intent))
        assertEquals("请总结", intent.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals("请总结", intent.clipData!!.getItemAt(0).text)
        assertGranted(intent)
    }

    @Test
    fun severalImagesAreSendMultipleImageWildcardWithEveryUriInClipData() {
        install("com.example.gem", "com.example.gem.Entry", "image/*", "text/plain")
        val files = listOf(file("1.png"), file("2.jpg"), file("3.png"))
        val mimes = listOf("image/png", "image/jpeg", "image/png")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(files.zip(mimes) { f, m -> OutgoingFile(f, m) }),
            Destination.App(listOf("com.example.gem"), "com.example.gem.Entry"),
        )

        assertTrue(result is DispatchResult.Sent && result.uriCount == 3 && !result.textAttached)
        val intent = started()
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals("image/*", intent.type)
        val uris = streams(intent)
        assertEquals(3, uris.size)
        assertEquals(3, uris.toSet().size)
        assertEquals(uris, clipUris(intent))
        val description = intent.clipData!!.description
        assertEquals(setOf("image/png", "image/jpeg"), (0 until description.mimeTypeCount).map(description::getMimeType).toSet())
        assertNull(intent.getStringExtra(Intent.EXTRA_TEXT))
        assertGranted(intent)
    }

    @Test
    fun transcriptPlusImagesIsSendMultipleFullWildcard() {
        install("com.example.chat", "com.example.chat.Share", "*/*")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(listOf(OutgoingFile(file("聊天记录.txt"), "text/plain"), OutgoingFile(file("a.png"), "image/png"))),
            Destination.App(listOf("com.example.chat"), "com.example.chat.Share"),
        )
        assertTrue(result is DispatchResult.Sent)
        val intent = started()
        assertEquals("*/*", intent.type)
        assertEquals(2, streams(intent).size)
        assertEquals(2, clipUris(intent).size)
        assertGranted(intent)
    }

    @Test
    fun textOnlyIsPlainSendWithoutStreamOrGrant() {
        install("com.example.notes", "com.example.notes.Share", "text/plain")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(emptyList(), text = "内联文本"),
            Destination.App(listOf("com.example.notes"), "com.example.notes.Share"),
        )
        assertTrue(result is DispatchResult.Sent && result.uriCount == 0 && result.textAttached)
        val intent = started()
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        assertEquals("内联文本", intent.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue(streams(intent).isEmpty())
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    @Test
    fun oversizedTextIsDroppedWhenFilesCarryTheContent() {
        install("com.example.chat", "com.example.chat.Share", "text/plain")
        val big = "字".repeat(IntentDispatcher.MAX_INLINE_TEXT_BYTES / 3 + 1)
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(listOf(OutgoingFile(file("t.txt"), "text/plain")), text = big),
            Destination.App(listOf("com.example.chat"), "com.example.chat.Share"),
        )
        assertTrue(result is DispatchResult.Sent && !result.textAttached)
        assertNull(started().getStringExtra(Intent.EXTRA_TEXT))
    }

    // MARK: refusals

    @Test
    fun notInstalledTargetIsAValueAndLaunchesNothing() {
        val chatgpt = BuiltInTargets.byId("chatgpt")!!
        val result = dispatcher.dispatch(app, DeliveryRequest(listOf(OutgoingFile(file("a.zip"), "application/zip"))), chatgpt)
        assertEquals(DispatchResult.NotInstalled(listOf("com.openai.chatgpt")), result)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun badRequestsAreRejectedWithoutLaunching() {
        val dest = Destination.Chooser
        assertEquals(DispatchResult.Rejected(RejectReason.EMPTY), dispatcher.dispatch(app, DeliveryRequest(emptyList()), dest))
        val outside = File(app.filesDir, "inbox/ready/x.zip").apply { parentFile!!.mkdirs(); writeText("x") }
        assertEquals(
            DispatchResult.Rejected(RejectReason.OUTSIDE_DELIVERIES),
            dispatcher.dispatch(app, DeliveryRequest(listOf(OutgoingFile(outside, "application/zip"))), dest),
        )
        val sneaky = File(dir, "../../files/inbox/ready/x.zip")
        assertEquals(
            DispatchResult.Rejected(RejectReason.OUTSIDE_DELIVERIES),
            dispatcher.dispatch(app, DeliveryRequest(listOf(OutgoingFile(sneaky, "application/zip"))), dest),
        )
        assertEquals(
            DispatchResult.Rejected(RejectReason.MISSING_FILE),
            dispatcher.dispatch(app, DeliveryRequest(listOf(OutgoingFile(File(dir, "gone.zip"), "application/zip"))), dest),
        )
        val big = "a".repeat(IntentDispatcher.MAX_INLINE_TEXT_BYTES + 1)
        assertEquals(DispatchResult.Rejected(RejectReason.TEXT_TOO_LARGE), dispatcher.dispatch(app, DeliveryRequest(emptyList(), text = big), dest))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    // MARK: fallback chain

    @Test
    fun missingDeclaredActivityFallsBackToSetPackage() {
        install("com.example.chat", "com.example.chat.NewShare", "application/zip")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(listOf(OutgoingFile(file("a.zip"), "application/zip"))),
            Destination.App(listOf("com.example.chat"), "com.example.chat.OldShare"),
        )
        assertEquals(DispatchResult.Sent(Route.PACKAGE, "com.example.chat", null, 1, false), result)
        val intent = started()
        assertNull(intent.component)
        assertEquals("com.example.chat", intent.`package`)
        assertGranted(intent)
    }

    @Test
    fun installedAppThatDeclaresNothingForTheMimeGoesToTheChooser() {
        install("com.example.gem", "com.example.gem.Entry", "image/*")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(listOf(OutgoingFile(file("a.zip"), "application/zip")), chooserTitle = "选择"),
            Destination.App(listOf("com.example.gem"), "com.example.gem.Entry"),
        )
        assertTrue(result is DispatchResult.Sent && result.viaChooser)
        val chooser = started()
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val inner = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, inner.action)
        assertEquals("application/zip", inner.type)
        assertEquals(1, streams(inner).size)
        assertGranted(chooser)
        assertTrue(chooser.clipData != null && chooser.clipData!!.itemCount == 1)
    }

    @Test
    fun secondPackageNameIsUsedWhenTheFirstIsAbsent() {
        install("com.example.intl", "com.example.intl.Share", "*/*")
        val result = dispatcher.dispatch(
            app,
            DeliveryRequest(listOf(OutgoingFile(file("a.zip"), "application/zip"))),
            Destination.App(listOf("com.example.cn", "com.example.intl"), "com.example.intl.Share"),
        )
        assertEquals(Route.EXPLICIT, (result as DispatchResult.Sent).route)
        assertEquals("com.example.intl", result.packageName)
    }

    @Test
    fun otherTargetUsesTheChooser() {
        val other = BuiltInTargets.byId("other")!!
        val result = dispatcher.dispatch(app, DeliveryRequest(listOf(OutgoingFile(file("a.zip"), "application/zip"))), other)
        assertTrue(result is DispatchResult.Sent && result.viaChooser && result.packageName == null)
        assertEquals(Intent.ACTION_CHOOSER, started().action)
    }

    @Test
    fun writersAreNotIntentDestinations() {
        assertNull(Destination.of(BuiltInTargets.byId("obsidian")!!))
        assertNull(Destination.of(BuiltInTargets.byId("folder")!!))
        assertEquals(Destination.Chooser, Destination.of(BuiltInTargets.byId("other")!!))
    }

    // MARK: helpers

    @Test
    fun commonMimeRules() {
        assertEquals("application/zip", IntentDispatcher.commonMime(listOf("application/zip")))
        assertEquals("image/*", IntentDispatcher.commonMime(listOf("image/png", "image/jpeg")))
        assertEquals("*/*", IntentDispatcher.commonMime(listOf("text/plain", "image/png")))
        assertEquals("image/png", IntentDispatcher.commonMime(listOf("IMAGE/PNG", "image/png")))
        assertEquals("application/octet-stream", IntentDispatcher.normalizedMime(""))
        assertEquals("application/octet-stream", IntentDispatcher.normalizedMime("zip"))
    }

    @Test
    fun providerOnlyServesDeliveries() {
        assertTrue(ShareFileProvider.isShareable(app, file("ok.zip")))
        assertFalse(ShareFileProvider.isShareable(app, ShareFileProvider.deliveriesDir(app)))
        assertFalse(ShareFileProvider.isShareable(app, File(app.cacheDir, "summaries/x.json")))
        assertFalse(ShareFileProvider.isShareable(app, File(app.cacheDir, "deliveries-evil/x.zip")))
    }
}
