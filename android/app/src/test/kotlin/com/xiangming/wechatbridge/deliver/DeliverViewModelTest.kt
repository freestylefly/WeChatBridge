package com.xiangming.wechatbridge.deliver

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.Evidence
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.core.inbox.Inbox
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.core.scene.WeChatScene
import com.xiangming.wechatbridge.data.DeliveryStatus
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.data.SceneStore
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import com.xiangming.wechatbridge.receive.UriImporter
import com.xiangming.wechatbridge.saf.FakeTreeHost
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.saf.TreeStore
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.time.ZoneId
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeliverViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")
    private lateinit var app: Application
    private lateinit var main: ExecutorCoroutineDispatcher
    private lateinit var job: Job
    private lateinit var inbox: Inbox
    private lateinit var relay: RelayStore
    private lateinit var preferences: Preferences
    private lateinit var scenes: SceneStore
    private lateinit var deliveries: File
    private val viewModels = mutableListOf<DeliverViewModel>()

    private val sent: MutableList<Pair<DeliveryRequest, TargetProfile>> = Collections.synchronizedList(mutableListOf())
    private val copied: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var nextResult: ((DeliveryRequest, TargetProfile) -> DispatchResult)? = null
    private val notInstalled = mutableSetOf<String>()

    private val fakeDispatch = Dispatch { _: Context, request, profile ->
        sent += request to profile
        nextResult?.invoke(request, profile)
            ?: DispatchResult.Sent(Route.EXPLICIT, profile.packageName, profile.sendActivity, request.files.size, request.text != null)
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        job = Job()
        val scope = CoroutineScope(Dispatchers.IO + job)
        inbox = Inbox(File(temp.root, "files/inbox"))
        deliveries = File(temp.root, "cache/deliveries")
        relay = RelayStore(inbox, File(temp.root, "cache/Relay"), deliveries, scope)
        preferences = Preferences.create(scope) { File(temp.root, "files/prefs.preferences_pb") }
        scenes = SceneStore(File(temp.root, "files"))
    }

    @After
    fun tearDown() {
        // Clear the view models on main, as the framework would.
        runBlocking(main) { viewModels.forEach { clear(it) } }
        runBlocking { job.cancel(); job.join() }
        Dispatchers.resetMain()
        main.close()
    }

    // region Helpers

    private class ZipStream(private val file: File, private val name: String = "聊天记录.zip") : ShareItem.Stream {
        override val mimeType: String = "application/zip"
        override val loadStrategy: LoadStrategy = LoadStrategy.FILE_REPRESENTATION
        override fun displayName(): String = name
        override fun open(): InputStream = ByteArrayInputStream(file.readBytes())
    }

    private fun fixture(name: String): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "ios/Tests/Fixtures/$name")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixture $name not found above ${File("").absolutePath}")
    }

    /** Imports each fixture as its own batch and waits for the relay to summarize them. */
    private fun batches(vararg names: String): List<UUID> {
        val importer = UriImporter(inbox, buildVersion = "1", zone = zone)
        val ids = names.map { name ->
            (importer.importBlocking(listOf(ZipStream(fixture(name))), collect = false) as ImportOutcome.Saved).batchId
        }
        runBlocking {
            relay.reload()
            await(relay.entries) { list -> ids.all { id -> list.any { it.id == id && it.summary != null } } }
        }
        return ids
    }

    private fun viewModel(
        ids: List<UUID>,
        profiles: List<TargetProfile> = BuiltInTargets.all,
        trees: TreeStore? = null,
    ): DeliverViewModel = DeliverViewModel(
        batchIds = ids,
        relayStore = relay,
        preferences = preferences,
        sceneStore = scenes,
        dispatch = fakeDispatch,
        copyPrompt = { copied += it; PromptClipboard.Result.Copied(systemConfirms = true) },
        installation = { profile ->
            when {
                profile.isWriter || profile.kind == TargetKind.CHOOSER -> Installation.NOT_AN_APP
                profile.id in notInstalled -> Installation.NOT_INSTALLED
                else -> Installation.INSTALLED
            }
        },
        newWorkDirectory = { File(deliveries, UUID.randomUUID().toString()).apply { mkdirs() } },
        profiles = profiles,
        trees = trees,
        zone = zone,
    ).also { viewModels += it }

    private fun <T> await(flow: StateFlow<T>, condition: (T) -> Boolean): T =
        runBlocking { withTimeout(15_000) { flow.first(condition) } }

    private fun DeliverViewModel.loaded(): DeliverUiState = await(state) { !it.loading }

    private fun DeliverViewModel.ready(targetId: String): Preview.Ready {
        loaded()
        runBlocking(main) { selectTarget(targetId) }
        val s = await(state) { it.selectedTargetId == targetId && it.preview !is Preview.Planning && it.preview !is Preview.Idle }
        return s.preview as? Preview.Ready ?: error("expected a plan, got ${s.preview}")
    }

    private fun DeliverViewModel.sendAndWait(): DeliverUiState {
        val before = state.value.progress.sent
        runBlocking(main) { send(app) }
        return await(state) { !it.busy && (it.progress.sent > before || it.feedback != null) }
    }

    /** `ViewModel.clear()` is internal to lifecycle; go through the store as the framework does. */
    private fun clear(vm: DeliverViewModel) {
        val store = androidx.lifecycle.ViewModelStore()
        store.put("vm", vm)
        store.clear()
    }

    private fun defaultScene(instruction: String = "请按要点总结。"): WeChatScene {
        val scene = WeChatScene(name = "测试场景", instruction = instruction, outputSpec = "", enabled = true)
        scenes.setSettings(SceneSettings(listOf(scene), defaultSceneID = scene.id))
        return scene
    }

    // endregion

    @Test
    fun successMarksBatchesDeliveredToTarget() {
        val scene = defaultScene()
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        val loaded = vm.loaded()
        assertEquals(scene.id, loaded.sceneId)
        assertEquals(SceneMatchSource.DEFAULT_SCENE, loaded.sceneSource)
        assertTrue(loaded.prompt.contains("请按要点总结。"))

        val preview = vm.ready("chatgpt")
        assertEquals(DeliveryFormat.ARCHIVE, preview.format)
        assertEquals(1, preview.groups.size)

        val after = vm.sendAndWait()
        assertTrue(after.progress.complete)
        assertEquals(SendBlock.ALL_SENT, after.sendBlock)
        val feedback = after.feedback as SendFeedback.Sent
        assertEquals(PromptRoute.BOTH, feedback.prompt)
        assertTrue(feedback.allSent)

        await(vm.state) { it.delivered }
        val entry = relay.entry(ids.single())!!
        assertEquals(DeliveryStatus.DELIVERED, entry.delivery)
        assertEquals("chatgpt", entry.batch.targetName)
        assertEquals(scene.id, entry.batch.sceneId)
        assertEquals("chatgpt", runBlocking { preferences.current().lastTarget })

        // ChatGPT reads EXTRA_TEXT: the prompt goes there and to the clipboard.
        val (request, profile) = sent.single()
        assertEquals("chatgpt", profile.id)
        assertEquals(loaded.prompt.trim(), request.text)
        assertEquals(listOf(loaded.prompt.trim()), copied.toList())
        assertTrue(request.files.single().file.name.endsWith(".zip"))

        // Group memory advances under the chat's name.
        val chat = after.chatName
        if (chat != null) {
            val memory = scenes.memories.value[GroupName.normalize(chat)]
            assertNotNull(memory)
            assertEquals(scene.id, memory!!.lastSceneID)
            assertTrue(memory.senders.isNotEmpty())
        }
    }

    @Test
    fun threeGroupsNeedTwoContinuations() {
        val one = TargetProfile(
            id = "one-at-a-time",
            displayNameKey = null,
            label = "单个",
            kind = TargetKind.APP,
            packageNames = listOf("example.one"),
            maxAttachments = 1,
            formats = listOf(DeliveryFormat.ARCHIVE, DeliveryFormat.TRANSCRIPT_ONLY),
            formatEvidence = Evidence.DECLARED,
        )
        defaultScene()
        val ids = batches("group-a.zip", "group-a-later.zip", "interleave.zip")
        val vm = viewModel(ids, profiles = listOf(one))
        assertEquals(3, vm.loaded().batchCount)
        val preview = vm.ready(one.id)
        assertEquals(3, preview.groups.size)
        assertEquals(Progress(0, 3), vm.state.value.progress)
        assertFalse(vm.state.value.progress.isContinuation)

        val first = vm.sendAndWait()
        assertEquals(1, first.progress.sent)
        assertTrue(first.progress.isContinuation)
        assertEquals(2, first.progress.next)
        assertTrue(first.canSend)
        await(vm.state) { it.delivered }
        assertEquals(DeliveryStatus.DELIVERED, relay.entry(ids[0])!!.delivery)
        assertTrue(ids.all { relay.entry(it)!!.batch.targetName == "单个" })

        val second = vm.sendAndWait()
        assertEquals(2, second.progress.sent)
        assertEquals(3, second.progress.next)
        assertTrue(second.canSend)

        val third = vm.sendAndWait()
        assertTrue(third.progress.complete)
        assertFalse(third.canSend)
        assertEquals(SendBlock.ALL_SENT, third.sendBlock)

        assertEquals(3, sent.size)
        assertTrue(sent.all { it.first.files.size == 1 })
        // The prompt rides with the first group only, and is copied once.
        assertNotNull(sent[0].first.text)
        assertNull(sent[1].first.text)
        assertNull(sent[2].first.text)
        assertEquals(1, copied.size)

        // Nothing more to send: a fourth tap does nothing.
        runBlocking(main) { vm.send(app) }
        runBlocking(main) { }
        assertEquals(3, sent.size)
    }

    @Test
    fun planFailureOffersSendingOriginalFiles() {
        val ids = batches("group-a.zip", "files-only.zip")
        val vm = viewModel(ids)
        vm.loaded()
        runBlocking(main) { vm.selectTarget("doubao") }
        val failed = await(vm.state) { it.selectedTargetId == "doubao" && it.preview is Preview.Failed }
        val preview = failed.preview as Preview.Failed
        assertEquals(PlanFailure.NO_TRANSCRIPT, preview.reason)
        assertTrue(preview.canSendOriginal)
        assertTrue(failed.offersOriginal)
        assertEquals(SendBlock.PLAN_FAILED, failed.sendBlock)

        runBlocking(main) { vm.sendOriginal() }
        val ready = await(vm.state) { it.preview is Preview.Ready }
        val plan = ready.preview as Preview.Ready
        assertEquals(DeliveryFormat.ARCHIVE, plan.format)
        assertEquals(2, plan.fileCount)
        assertTrue(ready.canSend)
    }

    @Test
    fun plannerNoArchiveAlsoOffersOriginal() {
        // A transcript-only target with no archive fallback, and summaries
        // not known yet: the planner itself throws NO_ARCHIVE.
        val textOnly = TargetProfile(
            id = "text-only",
            displayNameKey = null,
            label = "TXT",
            kind = TargetKind.APP,
            packageNames = listOf("example.txt"),
            formats = listOf(DeliveryFormat.TRANSCRIPT_ONLY),
            formatEvidence = Evidence.DECLARED,
        )
        val importer = UriImporter(inbox, buildVersion = "1", zone = zone)
        val id = (importer.importBlocking(listOf(ZipStream(fixture("files-only.zip"))), collect = false) as ImportOutcome.Saved).batchId
        val vm = viewModel(listOf(id), profiles = listOf(textOnly))
        vm.loaded()
        val failed = await(vm.state) { it.preview is Preview.Failed || it.preview is Preview.Ready }
        // Either the summary already said "not a chat" (format refused up front)
        // or the planner found no transcript: both offer the original file.
        if (failed.preview is Preview.Failed) {
            assertTrue((failed.preview as Preview.Failed).canSendOriginal)
            runBlocking(main) { vm.sendOriginal() }
            val ready = await(vm.state) { it.preview is Preview.Ready }
            assertEquals(DeliveryFormat.ARCHIVE, (ready.preview as Preview.Ready).format)
        } else {
            // All batches unparsable: iOS sends the original ZIP straight away.
            assertEquals(DeliveryFormat.ARCHIVE, (failed.preview as Preview.Ready).format)
        }
    }

    @Test
    fun archiveOverrideAppliesToThisDeliveryOnly() {
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        val txt = vm.ready("doubao")
        assertEquals(DeliveryFormat.TRANSCRIPT_AND_IMAGES, txt.format)
        assertTrue(txt.omitted.isNotEmpty()) // the video and the PDF
        assertTrue(vm.state.value.offersOriginal)

        runBlocking(main) { vm.sendOriginal() }
        val zip = await(vm.state) { (it.preview as? Preview.Ready)?.format == DeliveryFormat.ARCHIVE }
        assertEquals(DeliveryFormat.ARCHIVE, zip.formatOverride)
        assertFalse(zip.offersOriginal)
        assertTrue(runBlocking { preferences.current().formatOverrides }.isEmpty())

        // Another target and back: the one-off is gone.
        vm.ready("chatgpt")
        assertEquals(DeliveryFormat.TRANSCRIPT_AND_IMAGES, vm.ready("doubao").format)
        assertNull(vm.state.value.formatOverride)

        // Sent as ZIP once; the next panel starts from 豆包's own default again.
        runBlocking(main) { vm.sendOriginal() }
        await(vm.state) { (it.preview as? Preview.Ready)?.format == DeliveryFormat.ARCHIVE }
        vm.sendAndWait()
        await(vm.state) { it.delivered }
        assertTrue(sent.single().first.files.single().file.name.endsWith(".zip"))
        assertTrue(runBlocking { preferences.current().formatOverrides }.isEmpty())

        val next = viewModel(ids)
        assertEquals("doubao", next.loaded().targets.first().id) // last used first
        assertEquals(DeliveryFormat.TRANSCRIPT_AND_IMAGES, next.ready("doubao").format)
    }

    @Test
    fun doubaoDefaultsToTxtAndImagesWithPromptOnClipboard() {
        defaultScene("帮我整理群里的结论。")
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        val preview = vm.ready("doubao")
        assertEquals(DeliveryFormat.TRANSCRIPT_AND_IMAGES, preview.format)
        val files = preview.groups.single()
        assertEquals("聊天记录.txt", files.first().name)
        assertTrue(files.drop(1).isNotEmpty() && files.drop(1).all { it.mimeType.startsWith("image/") })

        val after = vm.sendAndWait()
        val (request, _) = sent.single()
        assertNull("豆包 drops EXTRA_TEXT: the prompt must not ride there", request.text)
        assertEquals(1, copied.size)
        assertTrue(copied.single().contains("帮我整理群里的结论。"))
        val feedback = after.feedback as SendFeedback.Sent
        assertEquals(PromptRoute.CLIPBOARD, feedback.prompt)
        assertTrue(feedback.hint.pastePrompt)
        assertEquals(files.map { it.file }, request.files.map { it.file })
    }

    @Test
    fun notInstalledTargetIsDistinguishable() {
        notInstalled += "doubao"
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        val loaded = vm.loaded()
        val doubao = loaded.targets.first { it.id == "doubao" }
        assertEquals(Installation.NOT_INSTALLED, doubao.installation)
        assertFalse(doubao.isInstalled)
        assertTrue(loaded.targets.first { it.id == "chatgpt" }.isInstalled)
        // The panel does not open on a greyed-out tile.
        assertTrue(loaded.selectedTarget?.isInstalled == true)

        vm.ready("doubao")
        val state = vm.state.value
        assertEquals(SendBlock.NOT_INSTALLED, state.sendBlock)
        runBlocking(main) { vm.send(app) }
        runBlocking(main) { }
        assertTrue(sent.isEmpty())

        // Uninstalled after the panel opened: the dispatcher says so.
        nextResult = { _, profile -> DispatchResult.NotInstalled(profile.packageNames) }
        vm.ready("chatgpt")
        val after = vm.sendAndWait()
        assertTrue(after.feedback is SendFeedback.NotInstalled)
        assertEquals(Installation.NOT_INSTALLED, after.targets.first { it.id == "chatgpt" }.installation)
        assertEquals(0, after.progress.sent)
        assertEquals(DeliveryStatus.PENDING, relay.entry(ids.single())!!.delivery)
    }

    @Test
    fun launchFailureIsRecordedAndCanBeRetried() {
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        vm.ready("chatgpt")
        nextResult = { _, _ -> DispatchResult.LaunchFailed("ActivityNotFoundException") }
        val failed = vm.sendAndWait()
        assertTrue(failed.feedback is SendFeedback.LaunchFailed)
        assertEquals(0, failed.progress.sent)
        assertTrue(failed.canSend)
        await(relay.entries) { list -> list.any { it.id == ids.single() && it.delivery == DeliveryStatus.FAILED } }

        nextResult = null
        vm.sendAndWait()
        await(vm.state) { it.delivered }
        assertEquals(DeliveryStatus.DELIVERED, relay.entry(ids.single())!!.delivery)
    }

    @Test
    fun writersAskForAFolder() {
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        vm.loaded()
        runBlocking(main) { vm.selectTarget("obsidian") }
        val state = await(vm.state) { it.selectedTargetId == "obsidian" && it.preview is Preview.NeedsFolder }
        assertEquals(TargetKind.VAULT, (state.preview as Preview.NeedsFolder).kind)
        assertTrue(state.selectedTarget!!.isWriter)
        assertEquals(SendBlock.NEEDS_FOLDER, state.sendBlock)

        runBlocking(main) { vm.selectTarget("folder") }
        val folder = await(vm.state) { it.selectedTargetId == "folder" && it.preview is Preview.NeedsFolder }
        assertEquals(TargetKind.FOLDER, (folder.preview as Preview.NeedsFolder).kind)
    }

    @Test
    fun unsentPackageIsRemovedOnTargetChangeAndClose() {
        val ids = batches("group-a.zip")
        val vm = viewModel(ids)
        vm.ready("chatgpt")
        val firstDirs = deliveries.listFiles().orEmpty().toSet()
        assertEquals(1, firstDirs.size)
        vm.ready("doubao")
        val dirs = deliveries.listFiles().orEmpty().toSet()
        assertEquals(1, dirs.size)
        assertFalse(firstDirs.single().exists())
        runBlocking(main) { vm.close() }
        assertTrue(deliveries.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun missingBatchesBlockSending() {
        val vm = viewModel(listOf(UUID.randomUUID()))
        val state = vm.loaded()
        assertTrue(state.missingBatches)
        assertEquals(SendBlock.MISSING_BATCHES, state.sendBlock)
    }

    // region SAF writing (A4.1)

    private val host = FakeTreeHost()
    private val vaultUri: Uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AVault")

    private fun treeStore(): TreeStore =
        TreeStore(app.getSharedPreferences("trees-${UUID.randomUUID()}", Context.MODE_PRIVATE), host)

    private fun DeliverViewModel.folder(targetId: String, status: TreeStatus): DeliverUiState {
        loaded()
        runBlocking(main) { selectTarget(targetId) }
        return await(state) { it.selectedTargetId == targetId && it.folder?.status == status }
    }

    private fun DeliverViewModel.writeAndWait(): DeliverUiState {
        runBlocking(main) { send(app) }
        return await(state) { !it.busy && it.writeFeedback != null }
    }

    @Test
    fun grantedVaultWritesTheNoteAndRecordsDelivery() {
        val scene = defaultScene()
        val trees = treeStore()
        assertEquals(TreeStatus.GRANTED, trees.grant(TargetKind.VAULT, vaultUri))
        val ids = batches("group-a.zip")
        val vm = viewModel(ids, trees = trees)
        val ready = vm.folder("obsidian", TreeStatus.GRANTED)
        assertTrue(ready.preview is Preview.NeedsFolder)
        assertEquals("微信流", ready.folder!!.subfolder)
        assertEquals("Vault", ready.folder!!.folderName.orEmpty().substringAfterLast(':'))
        assertTrue(ready.canSend)

        val after = vm.writeAndWait()
        val saved = after.writeFeedback as WriteFeedback.Saved
        val note = saved.notes.single()
        assertTrue(note, note.startsWith("微信流/") && note.endsWith("的聊天.md"))
        val tree = host.tree(vaultUri)
        assertNotNull(tree.text(note))
        assertTrue(tree.names("微信流/附件").any { it.endsWith(".zip") })
        assertTrue(after.delivered)
        assertEquals(SendBlock.ALL_SENT, after.sendBlock)
        assertTrue(sent.isEmpty())

        val entry = relay.entry(ids.single())!!
        assertEquals(DeliveryStatus.DELIVERED, entry.delivery)
        assertEquals("obsidian", entry.batch.targetName)
        assertEquals(scene.id, entry.batch.sceneId)
        assertEquals("obsidian", runBlocking { preferences.current().lastTarget })
    }

    @Test
    fun ungrantedFolderAsksForAPickerThenWrites() {
        val trees = treeStore()
        val ids = batches("group-a.zip")
        val vm = viewModel(ids, trees = trees)
        val state = vm.folder("folder", TreeStatus.NOT_CHOSEN)
        assertEquals(SendBlock.NEEDS_FOLDER, state.sendBlock)

        // The send button asks for a folder instead of sending.
        runBlocking(main) { vm.send(app) }
        assertEquals(TargetKind.FOLDER, await(vm.state) { it.folderRequest != null }.folderRequest)
        runBlocking(main) { vm.consumeFolderRequest() }

        val picked = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocs")
        runBlocking(main) { vm.onFolderPicked(picked) }
        val granted = await(vm.state) { it.folder?.status == TreeStatus.GRANTED }
        assertNull(granted.folderRequest)
        assertTrue(granted.canSend)
        assertEquals(picked, trees.root(TargetKind.FOLDER).uri)

        val after = vm.writeAndWait()
        assertTrue(after.writeFeedback is WriteFeedback.Saved)
        assertEquals(DeliveryStatus.DELIVERED, relay.entry(ids.single())!!.delivery)
    }

    @Test
    fun cancelledOrRefusedPickerLeavesThePanelAsking() {
        val trees = treeStore()
        val vm = viewModel(batches("group-a.zip"), trees = trees)
        vm.folder("obsidian", TreeStatus.NOT_CHOSEN)
        runBlocking(main) { vm.requestFolder() }
        runBlocking(main) { vm.onFolderPicked(null) }
        assertEquals(SendBlock.NEEDS_FOLDER, vm.state.value.sendBlock)

        host.refuse = true
        runBlocking(main) { vm.requestFolder() }
        runBlocking(main) { vm.onFolderPicked(vaultUri) }
        val failed = await(vm.state) { it.writeFeedback != null }
        assertEquals(WriteFailure.NOT_GRANTED, (failed.writeFeedback as WriteFeedback.Failed).reason)
        assertEquals(SendBlock.NEEDS_FOLDER, failed.sendBlock)
    }

    @Test
    fun revokedGrantAsksToPickAgainInsteadOfCrashing() {
        val trees = treeStore()
        trees.grant(TargetKind.VAULT, vaultUri)
        val ids = batches("group-a.zip")

        // Revoked before the panel opened.
        host.revoke(vaultUri)
        val vm = viewModel(ids, trees = trees)
        val lost = vm.folder("obsidian", TreeStatus.LOST)
        assertEquals(SendBlock.NEEDS_FOLDER, lost.sendBlock)

        // Revoked between opening and sending.
        trees.grant(TargetKind.VAULT, vaultUri)
        runBlocking(main) { vm.selectTarget("folder") }
        val ready = vm.folder("obsidian", TreeStatus.GRANTED)
        assertTrue(ready.canSend)
        host.revoke(vaultUri)
        val after = vm.writeAndWait()
        val failure = after.writeFeedback as WriteFeedback.Failed
        assertEquals(WriteFailure.FOLDER_LOST, failure.reason)
        assertEquals(TreeStatus.LOST, after.folder!!.status)
        assertEquals(SendBlock.NEEDS_FOLDER, after.sendBlock)
        assertFalse(after.delivered)
        assertEquals(DeliveryStatus.PENDING, relay.entry(ids.single())!!.delivery)

        runBlocking(main) { vm.send(app) }
        assertEquals(TargetKind.VAULT, await(vm.state) { it.folderRequest != null }.folderRequest)
    }

    // endregion

    // region Group binding (A4.3)

    @Test
    fun boundGroupIsPreselectedForALaterImportOfTheSameGroup() {
        val other = WeChatScene(name = "默认场景", instruction = "默认。", outputSpec = "", enabled = true)
        val weekly = WeChatScene(name = "周报场景", instruction = "写周报。", outputSpec = "", enabled = true)
        scenes.setSettings(SceneSettings(listOf(other, weekly), defaultSceneID = other.id))

        val first = viewModel(batches("group-a.zip"))
        val opened = first.loaded()
        assertEquals(other.id, opened.sceneId)
        assertEquals(SceneMatchSource.DEFAULT_SCENE, opened.sceneSource)
        assertTrue("an Android archive has no group name", opened.group.needsChoice)

        runBlocking(main) { first.createGroup("项目群") }
        await(first.state) { s -> s.group.known.any { it.displayName == "项目群" } }
        assertEquals("项目群", first.state.value.group.name)
        assertEquals(GroupSource.MANUAL, first.state.value.group.source)
        runBlocking(main) { first.selectScene(weekly.id) }
        runBlocking(main) { first.bindSceneToGroup() }
        await(first.state) { it.sceneSource == SceneMatchSource.BINDING }
        assertEquals(listOf(weekly.id), scenes.memories.value[GroupName.normalize("项目群")]!!.boundSceneIDs)

        val later = viewModel(batches("group-a-later.zip"))
        val state = later.loaded()
        assertEquals(weekly.id, state.sceneId)
        assertEquals(SceneMatchSource.FINGERPRINT, state.sceneSource)
        assertEquals("项目群", state.group.name)
        assertEquals(GroupSource.FINGERPRINT, state.group.source)
        assertFalse(state.group.needsChoice)
        assertTrue(state.prompt.contains("写周报。"))
    }

    @Test
    fun deliveryAdvancesGroupMemoryAndAPickedGroupPreselectsItsScene() {
        val other = WeChatScene(name = "默认场景", instruction = "默认。", outputSpec = "", enabled = true)
        val weekly = WeChatScene(name = "周报场景", instruction = "写周报。", outputSpec = "", enabled = true)
        scenes.setSettings(SceneSettings(listOf(other, weekly), defaultSceneID = other.id))
        scenes.bind("项目群", listOf(weekly.id), emptySet())

        val vm = viewModel(batches("group-a.zip"))
        val opened = vm.loaded()
        assertTrue(opened.group.needsChoice)
        assertTrue(opened.group.known.any { it.displayName == "项目群" })
        runBlocking(main) { vm.chooseGroup("项目群") }
        val chosen = await(vm.state) { it.group.source == GroupSource.MANUAL }
        assertEquals(weekly.id, chosen.sceneId)
        assertEquals(SceneMatchSource.BINDING, chosen.sceneSource)

        vm.ready("chatgpt")
        vm.sendAndWait()
        await(vm.state) { it.delivered }
        val memory = scenes.memories.value[GroupName.normalize("项目群")]!!
        assertEquals(weekly.id, memory.lastSceneID)
        assertNotNull(memory.lastSummaryAt)
        assertTrue(memory.senders.size >= 2)
        assertEquals("项目群", relay.entry(vm.batchIds.single())!!.batch.chatName)
    }

    @Test
    fun qwenInlineTextSendsPureImagesAndCopiesTranscriptToClipboard() {
        val vm = viewModel(batches("group-a.zip"))
        val preview = vm.ready("qwen")
        assertEquals(DeliveryFormat.INLINE_TEXT, preview.format)
        assertTrue(preview.inlineText)
        assertEquals(listOf(listOf("微信图片_20261020_1.png")), preview.groups.map { g -> g.map { it.name } })

        val after = vm.sendAndWait()
        val feedback = after.feedback as SendFeedback.Sent
        assertEquals(1, feedback.total)
        assertTrue(feedback.clipboard is PromptClipboard.Result.Copied)
        assertTrue(feedback.hint.pastePrompt)
        assertEquals(1, copied.size)
        assertTrue(copied.single().contains("早上好"))
        assertEquals(listOf("微信图片_20261020_1.png"), sent.single().first.files.map { it.file.name })
    }

    // endregion
}
