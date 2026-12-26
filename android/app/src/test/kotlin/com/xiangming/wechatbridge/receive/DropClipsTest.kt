package com.xiangming.wechatbridge.receive

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.summary.ShareOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** ClipData from a drag → the same [ShareItem]s (and batches) a system share gives. */
@RunWith(RobolectricTestRunner::class)
class DropClipsTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun clip(mimeTypes: Array<String>, vararg items: ClipData.Item): ClipData {
        val clip = ClipData(ClipDescription("drag", mimeTypes), items.first())
        for (item in items.drop(1)) clip.addItem(item)
        return clip
    }

    private val photo = Uri.parse("content://media/external/images/media/42")
    private val pdf = Uri.parse("content://com.android.providers.downloads.documents/document/7")

    @Test
    fun acceptsFilesTextAndLinksButNotIntents() {
        assertTrue(DropClips.accepts(setOf("text/plain")))
        assertTrue(DropClips.accepts(setOf("image/jpeg")))
        assertTrue(DropClips.accepts(setOf("video/mp4")))
        assertTrue(DropClips.accepts(setOf("application/pdf")))
        assertTrue(DropClips.accepts(setOf(ClipDescription.MIMETYPE_TEXT_URILIST)))
        assertTrue(DropClips.accepts(setOf(ClipDescription.MIMETYPE_TEXT_INTENT, "image/png")))
        assertFalse(DropClips.accepts(setOf(ClipDescription.MIMETYPE_TEXT_INTENT)))
        assertFalse(DropClips.accepts(emptySet()))
    }

    @Test
    fun aUriItemIsAFileWithTheDescriptionsType() {
        val items = DropClips.items(context, clip(arrayOf("image/jpeg"), ClipData.Item(photo)))
        val stream = items.single() as ContentStreamItem
        assertEquals(photo, stream.uri)
    }

    @Test
    fun plainTextIsAText() {
        val items = DropClips.items(context, clip(arrayOf("text/plain"), ClipData.Item("明天下午三点开会")))
        assertEquals(listOf(ShareItem.Text("明天下午三点开会")), items)
    }

    @Test
    fun htmlItemsUseTheirPlainText() {
        val items = DropClips.items(context, clip(arrayOf("text/html"), ClipData.Item("你好 世界", "<p>你好 <b>世界</b></p>")))
        assertEquals(listOf(ShareItem.Text("你好 世界")), items)
    }

    @Test
    fun aLinkAsTextOrAsUriListIsAText() {
        val link = "https://example.com/article?id=1"
        assertEquals(
            listOf(ShareItem.Text(link)),
            DropClips.items(context, clip(arrayOf("text/plain"), ClipData.Item(link))),
        )
        assertEquals(
            listOf(ShareItem.Text(link)),
            DropClips.items(context, clip(arrayOf(ClipDescription.MIMETYPE_TEXT_URILIST), ClipData.Item(Uri.parse(link)))),
        )
    }

    @Test
    fun mixedFilesAndTextKeepEveryItemFilesFirst() {
        val items = DropClips.items(
            context,
            clip(arrayOf("image/jpeg", "text/plain"), ClipData.Item("说明文字"), ClipData.Item(photo)),
        )
        assertEquals(2, items.size)
        assertEquals(photo, (items[0] as ContentStreamItem).uri)
        assertEquals(ShareItem.Text("说明文字"), items[1])
    }

    @Test
    fun severalUrisAreSeveralFilesOnceEachAndNeverOurOwn() {
        val own = Uri.parse("content://${context.packageName}.share/deliveries/a.zip")
        val items = DropClips.items(
            context,
            clip(
                arrayOf("image/jpeg", "application/pdf"),
                ClipData.Item(photo),
                ClipData.Item(pdf),
                ClipData.Item(photo),
                ClipData.Item(own),
            ),
        )
        assertEquals(listOf(photo, pdf), items.map { (it as ContentStreamItem).uri })
    }

    @Test
    fun aClipWithNothingUsableGivesNoItems() {
        val items = DropClips.items(context, clip(arrayOf("text/plain"), ClipData.Item("   ")))
        assertTrue(items.isEmpty())
    }

    /** A dragged link makes byte-for-byte the batch a 「分享链接」 makes: the note, `public.url`, share-origin.json. */
    @Test
    fun aDroppedLinkMakesTheSameBatchAsASharedLink() {
        val link = "https://example.com/post/9"
        val shared = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, link)
        }
        val fromShare = UriImporter(Inbox(File(temp.root, "a"))).importBlocking(ShareIntents.items(context, shared), collect = false)
        val fromDrop = UriImporter(Inbox(File(temp.root, "b")))
            .importBlocking(DropClips.items(context, clip(arrayOf("text/plain"), ClipData.Item(link))), collect = false)

        val a = fromShare as ImportOutcome.Saved
        val b = fromDrop as ImportOutcome.Saved
        assertEquals(a.items.map { it.displayName }, b.items.map { it.displayName })
        assertEquals(listOf(ShareOrigin.NOTE_CONTENT_TYPE), b.items.map { it.contentType })
        assertEquals(a.items.map { it.byteCount }, b.items.map { it.byteCount })
        val originA = File(a.directory, ShareOrigin.FILE_NAME)
        val originB = File(b.directory, ShareOrigin.FILE_NAME)
        assertTrue(originB.isFile)
        assertEquals(originA.readText(), originB.readText())
    }
}
