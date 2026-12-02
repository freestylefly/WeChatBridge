package com.xiangming.wechatbridge.core.inbox

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * The JSON written by the Mac / iOS `BatchManifest.encoder()` (pretty-printed,
 * sorted keys, `" : "` separators, ISO-8601 dates, upper-case UUIDs) must read
 * here, and what Android writes must use the same keys and value shapes.
 */
class SwiftInteropTest {
    private lateinit var temporary: TemporaryInbox

    @BeforeEach fun setUp() { temporary = TemporaryInbox() }
    @AfterEach fun tearDown() { temporary.tearDown() }

    private val batchId = UUID.fromString("E621E1F8-C36C-495A-93FC-0C247A3E6E5F")
    private val itemId = UUID.fromString("1B4E28BA-2FA1-11D2-883F-0016D3CCA427")

    private val swiftManifest = """
        {
          "action" : "codex",
          "batchID" : "E621E1F8-C36C-495A-93FC-0C247A3E6E5F",
          "createdAt" : "2026-02-25T06:13:20Z",
          "items" : [
            {
              "attachmentIndex" : 1,
              "byteCount" : 4096,
              "contentType" : "public.zip-archive",
              "displayName" : "聊天记录.zip",
              "id" : "1B4E28BA-2FA1-11D2-883F-0016D3CCA427",
              "itemIndex" : 0,
              "loadStrategy" : "fileURL",
              "relativePath" : "items/1B4E28BA-2FA1-11D2-883F-0016D3CCA427/聊天记录.zip"
            }
          ],
          "schemaVersion" : 1
        }
    """.trimIndent()

    private val swiftState = """
        {
          "action" : "custom",
          "chatName" : "产品讨论群",
          "outcome" : {
            "at" : "2026-02-25T06:15:00Z",
            "detail" : "Cursor 没有响应",
            "kind" : "failed"
          },
          "sceneID" : "weekly",
          "sceneName" : "周报",
          "schemaVersion" : 1,
          "targetName" : "Cursor"
        }
    """.trimIndent()

    private val swiftIntent = """
        {
          "action" : "custom",
          "requestedAt" : "2026-02-25T06:13:20Z",
          "schemaVersion" : 1,
          "targetBundleIdentifier" : "com.todesktop.230313mzl4w4u92",
          "targetDisplayName" : "Cursor"
        }
    """.trimIndent()

    @Test
    fun aSwiftManifestDecodes() {
        val manifest = BatchManifest.decode(swiftManifest.toByteArray())
        assertEquals(
            BatchManifest(
                batchId = batchId,
                createdAt = Instant.ofEpochSecond(1_772_000_000),
                items = listOf(
                    ManifestItem(
                        id = itemId,
                        displayName = "聊天记录.zip",
                        relativePath = "items/1B4E28BA-2FA1-11D2-883F-0016D3CCA427/聊天记录.zip",
                        contentType = "public.zip-archive",
                        byteCount = 4096,
                        itemIndex = 0,
                        attachmentIndex = 1,
                        loadStrategy = LoadStrategy.FILE_URL,
                    ),
                ),
                action = ShareAction.CODEX,
            ),
            manifest,
        )
    }

    @Test
    fun aSwiftStateAndIntentDecode() {
        assertEquals(
            BatchState(
                outcome = BatchOutcome(BatchOutcome.Kind.FAILED, "Cursor 没有响应", Instant.parse("2026-02-25T06:15:00Z")),
                action = ShareAction.CUSTOM,
                targetName = "Cursor",
                chatName = "产品讨论群",
                sceneId = "weekly",
                sceneName = "周报",
            ),
            BatchState.decode(swiftState.toByteArray()),
        )
        assertEquals(
            BatchIntent(
                ShareAction.CUSTOM,
                Instant.ofEpochSecond(1_772_000_000),
                "com.todesktop.230313mzl4w4u92",
                "Cursor",
            ),
            BatchIntent.decode(swiftIntent.toByteArray()),
        )
    }

    @Test
    fun aMinimalSwiftStateWithOnlyTheSchemaVersionDecodes() {
        val state = BatchState.decode("""{"schemaVersion":1}""".toByteArray())
        assertNull(state.outcome)
        assertNull(state.action)
    }

    @Test
    fun androidOutputUsesTheSwiftKeysAndValueShapes() {
        val manifest = BatchManifest.decode(swiftManifest.toByteArray())
        val reencoded = Json.parseToJsonElement(manifest.encode().toString(Charsets.UTF_8)).jsonObject
        assertEquals(Json.parseToJsonElement(swiftManifest), reencoded)

        val state = BatchState.decode(swiftState.toByteArray())
        assertEquals(
            Json.parseToJsonElement(swiftState),
            Json.parseToJsonElement(state.encode().toString(Charsets.UTF_8)),
        )
    }

    @Test
    fun nilOptionalsAreOmittedNotWrittenAsNull() {
        val state = BatchState(outcome = null, action = ShareAction.CODEX)
        val json = Json.parseToJsonElement(state.encode().toString(Charsets.UTF_8)).jsonObject
        assertEquals(setOf("action", "schemaVersion"), json.keys)
    }

    @Test
    fun datesAreWrittenInWholeSecondsWithAZSuffix() {
        val manifest = BatchManifest(batchId, Instant.parse("2026-02-25T06:13:20.987654Z"), emptyList())
        val json = Json.parseToJsonElement(manifest.encode().toString(Charsets.UTF_8)).jsonObject
        assertEquals("2026-02-25T06:13:20Z", json.getValue("createdAt").jsonPrimitive.content)
        assertEquals("E621E1F8-C36C-495A-93FC-0C247A3E6E5F", json.getValue("batchID").jsonPrimitive.content)
    }

    @Test
    fun offsetDatesAndLowerCaseUuidsAreAccepted() {
        val manifest = BatchManifest.decode(
            """{"schemaVersion":1,"batchID":"e621e1f8-c36c-495a-93fc-0c247a3e6e5f","createdAt":"2026-02-25T14:13:20+08:00","items":[]}"""
                .toByteArray(),
        )
        assertEquals(batchId, manifest.batchId)
        assertEquals(Instant.ofEpochSecond(1_772_000_000), manifest.createdAt)
        assertEquals(ShareAction.CLIPBOARD, manifest.action)
    }

    @Test
    fun anExplicitNullActionReadsAsClipboard() {
        val manifest = BatchManifest.decode(
            """{"schemaVersion":1,"batchID":"E621E1F8-C36C-495A-93FC-0C247A3E6E5F","createdAt":"2026-02-25T06:13:20Z","items":[],"action":null}"""
                .toByteArray(),
        )
        assertEquals(ShareAction.CLIPBOARD, manifest.action)
    }

    @Test
    fun malformedManifestsFailClosed() {
        val valid = Json.parseToJsonElement(swiftManifest).jsonObject
        val broken = listOf(
            JsonObject(valid - "schemaVersion"),
            JsonObject(valid - "batchID"),
            JsonObject(valid - "createdAt"),
            JsonObject(valid - "items"),
            JsonObject(valid + ("batchID" to kotlinx.serialization.json.JsonPrimitive("not-a-uuid"))),
            JsonObject(valid + ("createdAt" to kotlinx.serialization.json.JsonPrimitive("yesterday"))),
            JsonObject(valid + ("action" to kotlinx.serialization.json.JsonPrimitive("teleport"))),
        )
        for (json in broken) {
            assertThrows<Exception>(json.toString()) { BatchManifest.decode(json.toString().toByteArray()) }
        }
        assertThrows<Exception> { BatchState.decode("""{"outcome":null}""".toByteArray()) }
    }

    @Test
    fun aBatchCommittedOnTheMacLoadsHere() {
        val directory = File(temporary.inbox.ready, batchId.toString().uppercase())
        File(directory, "items/${itemId.toString().uppercase()}").mkdirs()
        File(directory, "items/${itemId.toString().uppercase()}/聊天记录.zip").writeBytes(ByteArray(4096))
        File(directory, "manifest.json").writeText(swiftManifest)
        File(directory, "state.json").writeText(swiftState)

        val batch = temporary.reader.loadBatches().single()
        assertEquals(batchId, batch.id)
        assertEquals(ShareAction.CUSTOM, batch.action)
        assertEquals("Cursor", batch.targetName)
        assertEquals("weekly", batch.sceneId)
        assertEquals(4096L, batch.byteCount)
        assertFalse(batch.isFirstSeen)
    }
}
