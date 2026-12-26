package com.xiangming.wechatbridge.data

import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.core.scene.WeChatScene
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class SceneStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val now = Instant.parse("2026-11-25T08:00:00Z")
    private fun store() = SceneStore(temp.root, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun defaultsWhenNoFiles() {
        val snapshot = store().current()
        assertEquals(SceneSettings.makeDefault().installOfficialScenes(), snapshot.settings)
        assertTrue(snapshot.memories.isEmpty())
    }

    @Test
    fun settingsAndMemoriesRoundTripInIosFormat() {
        val scene = WeChatScene(name = "周报", instruction = "总结", outputSpec = "", enabled = true)
        store().apply {
            setSettings(SceneSettings(listOf(scene), defaultSceneID = scene.id))
            rememberGroup(" 产品群 ", scene.id, setOf("alice"), Instant.parse("2026-11-24T10:00:00Z"))
            rememberGroup("产品群", scene.id, setOf("bob"), Instant.parse("2026-11-20T10:00:00Z"))
        }
        val reread = store().current()
        assertEquals(scene.id, reread.settings.defaultSceneID)
        val memory = reread.memories[GroupName.normalize("产品群")]
        assertNotNull(memory)
        assertEquals(scene.id, memory!!.lastSceneID)
        assertEquals(setOf("alice", "bob"), memory.senders)
        // The boundary only moves forward.
        assertEquals(Instant.parse("2026-11-24T10:00:00Z"), memory.lastSummaryAt)

        // Swift's default Date coding: seconds since 2001-01-01.
        val json = Json.parseToJsonElement(File(temp.root, SceneStore.MEMORIES_FILE).readText()).jsonObject
        val stored = json.getValue(GroupName.normalize("产品群")).jsonObject
        assertEquals((now.epochSecond - 978_307_200L).toDouble(), stored.getValue("updatedAt").jsonPrimitive.content.toDouble(), 0.001)
    }

    @Test
    fun bindKeepsSendersAndCorruptFileIsKept() {
        store().bind("销售群", listOf("a", "b"), setOf("carol"))
        assertEquals(listOf("a", "b"), store().current().memories.values.single().boundSceneIDs)

        File(temp.root, SceneStore.MEMORIES_FILE).writeText("{not json")
        val fresh = store()
        assertTrue(fresh.current().memories.isEmpty())
        assertNotNull(fresh.lastError.value)
        assertTrue(File(temp.root, SceneStore.MEMORIES_FILE + SceneStore.CORRUPT_SUFFIX).isFile)
    }
}
