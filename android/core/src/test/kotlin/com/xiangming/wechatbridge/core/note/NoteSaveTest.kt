package com.xiangming.wechatbridge.core.note

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Ported from macos/Tests/FolderDeliveryTests.swift: `NoteDelivery.save` over a [FileTreeWriter]. */
class NoteSaveTest {
    private class Cancelled : RuntimeException()

    @TempDir
    lateinit var root: File
    private lateinit var destination: File
    private lateinit var tree: FileTreeWriter

    @BeforeEach
    fun setUp() {
        destination = File(root, "saved").apply { mkdirs() }
        tree = FileTreeWriter(root)
    }

    private fun source(name: String = "chat.zip", data: ByteArray = "ZIP bytes".toByteArray()): File {
        val directory = File(root, UUID.randomUUID().toString()).apply { mkdir() }
        return File(directory, name).apply { writeBytes(data) }
    }

    private fun savedNames(): List<String> = destination.list()!!.sorted()

    private fun save(sources: List<File>, folder: String = "saved", check: () -> Unit = {}) =
        NoteDelivery.save(sources, tree, folder, check)

    @Test
    fun collisionsPreserveExistingFilesDirectoriesAndDanglingSymlinks() {
        val existing = File(destination, "chat.zip").apply { writeText("original") }
        val directory = File(destination, "chat (2).zip").apply { mkdir() }
        val child = File(directory, "keep").apply { writeText("inside directory") }
        val link = File(destination, "chat (3).zip").toPath()
        Files.createSymbolicLink(link, File(root, "absent").toPath())
        val a = source(data = "first".toByteArray())
        val b = source(data = "second".toByteArray())
        val saved = save(listOf(a, b))
        assertEquals(listOf("saved/chat (4).zip", "saved/chat (5).zip"), saved)
        assertEquals("first", File(root, saved[0]).readText())
        assertEquals("second", File(root, saved[1]).readText())
        assertEquals("original", existing.readText())
        assertEquals("inside directory", child.readText())
        assertEquals(File(root, "absent").toPath(), Files.readSymbolicLink(link))
        assertEquals("first", a.readText())
        assertEquals(5, savedNames().size)
    }

    @Test
    fun cancellationBeforeSavingDoesNotCreateAnything() {
        val original = source()
        assertThrows(Cancelled::class.java) { save(listOf(original)) { throw Cancelled() } }
        assertEquals(emptyList<String>(), savedNames())
        assertEquals("ZIP bytes", original.readText())
    }

    @Test
    fun cancellationDuringLargeFileCopyRemovesThePartialFile() {
        // No staging directory here (SAF has no rename): the partial file is
        // the output itself, and it must not survive.
        val bytes = ByteArray(3 * 1_048_576) { 0x5a }
        val original = source(data = bytes)
        var interrupted = false
        assertThrows(Cancelled::class.java) {
            save(listOf(original)) {
                val part = destination.listFiles()!!.firstOrNull()
                if (part != null && part.length() > 0) {
                    assertTrue(part.length() < bytes.size)
                    interrupted = true
                    throw Cancelled()
                }
            }
        }
        assertTrue(interrupted)
        assertEquals(emptyList<String>(), savedNames())
        assertArrayEquals(bytes, original.readBytes())
    }

    @Test
    fun cancellationAfterFirstPublishRollsBackTheWholeDelivery() {
        val a = source("a.zip")
        val b = source("b.zip")
        var interrupted = false
        assertThrows(Cancelled::class.java) {
            save(listOf(a, b)) {
                if (File(destination, "a.zip").exists()) {
                    interrupted = true
                    throw Cancelled()
                }
            }
        }
        assertTrue(interrupted)
        assertEquals(emptyList<String>(), savedNames())
        assertTrue(a.exists())
        assertTrue(b.exists())
    }

    @Test
    fun failedSourceLeavesNoPublishedFiles() {
        val a = source()
        val missing = File(root, "missing.zip")
        assertThrows(IOException::class.java) { save(listOf(a, missing)) }
        assertEquals(emptyList<String>(), savedNames())
        assertEquals("ZIP bytes", a.readText())
    }

    @Test
    fun invalidDestinationsAndNonRegularSourcesAreRejected() {
        val a = source()
        // A file, a missing folder (the remote-URL case has no counterpart).
        for (folder in listOf(a.parentFile.name + "/" + a.name, "missing")) {
            val error = assertThrows(NoteDeliveryException::class.java) { save(listOf(a), folder) }
            assertEquals(NoteDeliveryException.Reason.INVALID_FOLDER, error.reason)
        }
        val gone = FileTreeWriter(File(root, "gone"))
        assertThrows(NoteDeliveryException::class.java) { NoteDelivery.save(listOf(a), gone, "") }
        val link = File(root, "source-link.zip").toPath()
        Files.createSymbolicLink(link, a.toPath())
        for (item in listOf(root, link.toFile())) {
            val error = assertThrows(NoteDeliveryException::class.java) { save(listOf(item)) }
            assertEquals(NoteDeliveryException.Reason.INVALID_SOURCE, error.reason)
        }
        assertEquals(emptyList<String>(), savedNames())
        assertEquals("ZIP bytes", a.readText())
    }

    @Test
    fun safeNamesPreserveZipContentsAndExtensions() {
        val names = listOf("群".repeat(75) + ".zip", ".hidden.zip", "group: name\n.zip")
        val saved = save(names.map { source(it) })
        assertEquals(names.size, saved.size)
        for (path in saved) {
            val file = File(root, path)
            assertEquals(destination.canonicalFile, file.parentFile.canonicalFile)
            val name = file.name
            assertFalse(name.startsWith("."))
            assertFalse(name.contains(":"))
            assertFalse(name.contains("\n"))
            assertTrue(name.toByteArray().size <= 255)
            assertTrue(name.endsWith(".zip"))
            assertEquals("ZIP bytes", file.readText())
        }
    }

    @Test
    fun savingBesideSourceDoesNotReplaceIt() {
        val original = File(destination, "chat.zip").apply { writeText("keep this") }
        val saved = save(listOf(original))
        assertEquals(listOf("saved/chat (2).zip"), saved)
        assertEquals("keep this", original.readText())
        assertEquals("keep this", File(root, saved[0]).readText())
    }

    @Test
    fun concurrentDeliveriesNeverOverwriteEachOther() {
        val original = source()
        val results = Collections.synchronizedList(mutableListOf<String>())
        val failures = Collections.synchronizedList(mutableListOf<Throwable>())
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        repeat(8) {
            pool.execute {
                start.await()
                try {
                    results += save(listOf(original))
                } catch (e: Throwable) {
                    failures += e
                }
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        assertTrue(failures.isEmpty(), failures.toString())
        assertEquals(8, results.size)
        assertEquals(8, results.toSet().size)
        assertEquals(8, savedNames().size)
        for (result in results) assertEquals("ZIP bytes", File(root, result).readText())
    }

    @Test
    fun rollbackPreservesAnOutputReplacedByAnotherWriter() {
        val original = source()
        val output = File(destination, "chat.zip")
        val moved = File(root, "moved.zip")
        var replaced = false
        assertThrows(Cancelled::class.java) {
            save(listOf(original)) {
                if (!replaced && output.exists()) {
                    Files.move(output.toPath(), moved.toPath())
                    output.writeText("another writer")
                    replaced = true
                    throw Cancelled()
                }
            }
        }
        assertTrue(replaced)
        assertEquals(listOf("chat.zip"), savedNames())
        assertEquals("another writer", output.readText())
    }

    @Test
    fun emptyDeliveryCreatesNothing() {
        assertEquals(emptyList<String>(), save(emptyList()))
        assertEquals(emptyList<String>(), savedNames())
    }

    // ---- Kotlin-side cases ----

    @Test
    fun cleanupFailureIsReportedWithTheOriginalCause() {
        val failing = object : TreeWriter by tree {
            override fun remove(created: TreeWriter.Created) = throw IOException("cannot remove")
        }
        val a = source("a.zip")
        val b = source("b.zip")
        val error = assertThrows(NoteDeliveryException::class.java) {
            NoteDelivery.save(listOf(a, b), failing, "saved") {
                if (File(destination, "b.zip").exists()) throw Cancelled()
            }
        }
        assertEquals(NoteDeliveryException.Reason.CLEANUP_FAILED, error.reason)
        assertTrue(error.cause is Cancelled)
    }

    @Test
    fun aWriterThatSilentlyRenamesIsNeverTrustedForNumbering() {
        // createUnique asks createNew for each candidate in turn.
        val asked = mutableListOf<String>()
        val busy = object : TreeWriter by tree {
            override fun createNew(dir: String, name: String, write: (OutputStream) -> Unit): TreeWriter.Created? {
                asked += name
                return if (asked.size < 3) null else tree.createNew(dir, name, write)
            }

            // Delegation would forward the default method to `tree`; keep the interface's own.
            override fun createUnique(
                dir: String,
                name: String,
                numbering: (String, Int) -> String,
                write: (OutputStream) -> Unit,
            ) = super<TreeWriter>.createUnique(dir, name, numbering, write)
        }
        assertEquals(listOf("saved/x (3).txt"), NoteDelivery.save(listOf(source("x.txt")), busy, "saved"))
        assertEquals(listOf("x.txt", "x (2).txt", "x (3).txt"), asked)
    }

    @Test
    fun namingHelpersMatchSwift() {
        assertEquals("a (2).zip", NoteDelivery.numberedCopy("a.zip", 2))
        assertEquals("README (3)", NoteDelivery.numberedCopy("README", 3))
        assertEquals("a.zip", NoteDelivery.numberedCopy("a.zip", 1))
        assertEquals("群的聊天.md", NoteDelivery.numberedNote("群的聊天.md", 1))
        assertEquals("群的聊天 2.md", NoteDelivery.numberedNote("群的聊天.md", 2))
        val longExtension = "a." + "x".repeat(250)
        assertTrue(NoteDelivery.savedName(longExtension).toByteArray().size <= 200)
    }
}
