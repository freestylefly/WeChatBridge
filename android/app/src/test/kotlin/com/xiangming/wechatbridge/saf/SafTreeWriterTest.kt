package com.xiangming.wechatbridge.saf

import com.xiangming.wechatbridge.core.note.NoteDelivery
import com.xiangming.wechatbridge.core.note.NoteDeliveryException
import com.xiangming.wechatbridge.core.note.TreeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.ZoneId

class SafTreeWriterTest {
    private val ops = FakeDocumentOps()
    private val writer = SafTreeWriter(ops)
    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    private fun numbered(name: String, n: Int): String =
        if (n == 1) name else name.substringBeforeLast('.') + " $n." + name.substringAfterLast('.')

    @Test
    fun createNewRefusesTakenNameWithoutCreatingAnything() {
        ops.add(ops.rootId, "a.md", directory = false, text = "old")
        assertNull(writer.createNew("", "a.md") { it.write("new".toByteArray()) })
        assertTrue(ops.created.isEmpty())
        assertEquals("old", ops.text("a.md"))
    }

    @Test
    fun providerRenameIsDeletedAndReportedAsTaken() {
        // Someone creates the name between our check and createDocument: SAF answers "a (1).md".
        ops.beforeCreate = { parent, name -> if (name == "a.md") ops.add(parent, "a.md", directory = false, text = "theirs") }
        assertNull(writer.createNew("", "a.md") { it.write("ours".toByteArray()) })
        assertEquals(listOf("a.md"), ops.names(""))
        assertEquals("theirs", ops.text("a.md"))
        assertEquals(1, ops.deleted.size)
    }

    @Test
    fun createUniqueFallsBackToTheNextNumberAfterARename() {
        ops.add(ops.rootId, "a.md", directory = false, text = "1")
        var raced = false
        ops.beforeCreate = { parent, name ->
            if (name == "a 2.md" && !raced) {
                raced = true
                ops.add(parent, "a 2.md", directory = false, text = "2")
            }
        }
        val created = writer.createUnique("", "a.md", ::numbered) { it.write("3".toByteArray()) }
        assertEquals("a 3.md", created.path)
        assertEquals(listOf("a 2.md", "a 3.md", "a.md"), ops.names(""))
        assertEquals("3", ops.text("a 3.md"))
    }

    @Test
    fun aNameTheProviderAlwaysRewritesFailsInsteadOfLooping() {
        ops.renameOnCreate = { it.replace(':', '_') }
        assertThrows(IOException::class.java) { writer.createNew("", "a:b.md") { } }
        assertTrue(ops.names("").isEmpty())
    }

    @Test
    fun replaceTextTruncatesWithWt() {
        ops.add(ops.rootId, "note.md", directory = false, text = "a much longer original text")
        writer.replaceText("note.md", "short")
        assertEquals("short", ops.text("note.md"))
        assertEquals(listOf("wt"), ops.outputModes)
    }

    @Test
    fun removeDeletesOnlyTheFileThisWriterCreated() {
        writer.createDirectory("dir")
        val mine = writer.createNew("dir", "x.zip") { it.write(1) }!!
        // Replaced by another writer under the same name: a different document.
        ops.delete(ops.find("dir/x.zip")!!.id)
        ops.add(ops.find("dir")!!.id, "x.zip", directory = false, text = "theirs")
        writer.remove(mine)
        assertEquals("theirs", ops.text("dir/x.zip"))

        // Never a directory, even one at a path it was told about.
        writer.remove(TreeWriter.Created("dir", ops.find("dir")!!.id))
        assertNotNull(ops.find("dir"))

        val own = writer.createNew("dir", "y.zip") { it.write(1) }!!
        writer.remove(own)
        assertNull(ops.find("dir/y.zip"))
        writer.remove(own) // already gone: nothing
    }

    @Test
    fun failedWriteRemovesThePartialFile() {
        ops.failWritesAfter = 2
        assertThrows(IOException::class.java) { writer.createNew("", "big.bin") { it.write(ByteArray(10)) } }
        assertNull(ops.find("big.bin"))
    }

    @Test
    fun createDirectoryToleratesExistingAndRejectsAFileInTheWay() {
        writer.createDirectories("a/b")
        writer.createDirectories("a/b")
        assertTrue(writer.isDirectory("a/b"))
        assertEquals(listOf("b"), writer.list("a"))
        ops.add(ops.find("a")!!.id, "f", directory = false, text = "")
        assertThrows(IOException::class.java) { writer.createDirectory("a/f") }
        assertThrows(IOException::class.java) { writer.createDirectory("missing/x") }
        // A concurrent mkdir: SAF names ours "c (1)"; it is removed and the existing one used.
        ops.beforeCreate = { parent, name -> if (name == "c") ops.add(parent, "c", directory = true) }
        writer.createDirectory("a/c")
        assertEquals(listOf("b", "c", "f"), ops.names("a"))
    }

    @Test
    fun revokedGrantIsAnInvalidFolder() {
        assertTrue(writer.isWritableRoot())
        ops.granted = false
        assertFalse(writer.isWritableRoot())
        assertFalse(writer.exists(""))
        val error = assertThrows(NoteDeliveryException::class.java) {
            NoteDelivery.deliver(listOf(fixture("group-a.zip")), writer, "", "项目群", null, zone = zone)
        }
        assertEquals(NoteDeliveryException.Reason.INVALID_FOLDER, error.reason)
    }

    @Test
    fun deliverWritesNoteAndAttachmentsAndMergesTheSecondTime() {
        val first = NoteDelivery.deliver(listOf(fixture("group-a.zip")), writer, "", "项目群", "测试场景", zone = zone)
        assertEquals(listOf("微信流/项目群的聊天.md"), first)
        assertTrue(writer.isDirectory("微信流/附件"))
        assertTrue(ops.names("微信流/附件").any { it.endsWith(".zip") })
        val note = ops.text("微信流/项目群的聊天.md")!!
        assertTrue(note.contains("项目群"))

        val second = NoteDelivery.deliver(listOf(fixture("group-a-later.zip")), writer, "", "项目群", "测试场景", zone = zone)
        assertEquals(listOf("微信流/项目群的聊天.md"), second)
        assertEquals(1, ops.names("微信流").count { it.endsWith(".md") })
        assertTrue(ops.text("微信流/项目群的聊天.md")!!.length > note.length)
        assertTrue("wt" in ops.outputModes)
    }
}
