package com.xiangming.wechatbridge.deliver

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xiangming.wechatbridge.AppContainer
import com.xiangming.wechatbridge.core.deliver.BatchContent
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.ui.settings.TargetsViewModel
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.DeliveryPackage
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanException
import com.xiangming.wechatbridge.core.deliver.DeliveryPlanner
import com.xiangming.wechatbridge.core.deliver.FormatChoice
import com.xiangming.wechatbridge.core.deliver.FormatSelection
import com.xiangming.wechatbridge.core.deliver.PromptChannel
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import com.xiangming.wechatbridge.core.scene.GroupName
import com.xiangming.wechatbridge.core.note.NoteDelivery
import com.xiangming.wechatbridge.core.note.NoteDeliveryException
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.core.scene.SceneResolution
import com.xiangming.wechatbridge.core.scene.ScenePrompt
import com.xiangming.wechatbridge.core.scene.SceneSettings
import com.xiangming.wechatbridge.core.scene.GroupMemory
import com.xiangming.wechatbridge.core.summary.RelaySummary
import com.xiangming.wechatbridge.core.transcript.BatchInsights
import com.xiangming.wechatbridge.data.Preferences
import com.xiangming.wechatbridge.data.RelayEntry
import com.xiangming.wechatbridge.data.RelayStore
import com.xiangming.wechatbridge.data.SceneStore
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.saf.TreeStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId
import java.util.UUID
import com.xiangming.wechatbridge.core.deliver.DeliveryRequest as PlanRequest

/**
 * The delivery panel's state machine. Port of the logic half of iOS
 * `DeliverySheet`: pick a target, pick a scene, plan a preview, switch format,
 * send, continue group by group, record the outcome, update group memory.
 *
 * Every action runs on the main thread ([viewModelScope]); planning and all
 * disk work run on [ioDispatcher].
 *
 * Android differences from iOS:
 * - 「已交给 X」 is recorded as soon as the first group's `startActivity`
 *   returns (android-plan §2.3); there is no share-sheet completion to wait for,
 *   so there is no "cancelled" callback either. A launch that fails is recorded
 *   as failed instead.
 * - Packages already handed out are not deleted on close: the target reads the
 *   URIs after we return. `RelayStore.pruneHistory` ages them out.
 * - The one-off format ([chooseFormat], [sendOriginal]) is dropped when the
 *   target changes; on iOS `forceArchive` stays on for the whole sheet.
 * - TXT + images go as they are; the iOS PDF folding and Photos export have no
 *   Android counterpart.
 * - Obsidian and the folder are written through SAF ([TreeStore], A4.1): the
 *   panel shows [Preview.NeedsFolder] with [DeliverUiState.folder]; without a
 *   granted root, sending asks for one ([DeliverUiState.folderRequest]).
 * - Which group this is goes through [SceneBinding] (A4.3): by fingerprint
 *   mostly, or picked / created by hand when not recognized.
 */
class DeliverViewModel(
    batchIds: List<UUID>,
    private val relayStore: RelayStore,
    private val preferences: Preferences,
    private val sceneStore: SceneStore,
    private val dispatch: Dispatch,
    /** [PromptClipboard.copy]. */
    private val copyPrompt: (String) -> PromptClipboard.Result,
    /** Package-manager lookup; runs on [ioDispatcher]. */
    private val installation: (TargetProfile) -> Installation,
    /** A fresh, empty directory under `cacheDir/deliveries/` ([ShareFileProvider.newDeliveryDir]). */
    private val newWorkDirectory: () -> File,
    private val labels: DeliverLabels = DeliverLabels.Plain,
    /** Built-in plus custom profiles, before the user's arrangement. */
    private val profiles: List<TargetProfile> = BuiltInTargets.all,
    /** Custom targets (「添加 App」) found in the saved order; runs on [ioDispatcher]. */
    private val customProfiles: (List<String>) -> List<TargetProfile> = { emptyList() },
    /** Set when delivering a 分批收集 collection; frozen on the first send. */
    private val collectionId: UUID? = null,
    /** Preselect this target (quick delivery) instead of the first in the grid. */
    private val initialTargetId: String? = null,
    /** The SAF roots for Obsidian / folder; null leaves them at [SendBlock.NEEDS_FOLDER]. */
    private val trees: TreeStore? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val zone: ZoneId = ZoneId.systemDefault(),
) : ViewModel() {
    val batchIds: List<UUID> = batchIds.distinct()

    private val _state = MutableStateFlow(DeliverUiState(batchCount = this.batchIds.size))
    val state: StateFlow<DeliverUiState> = _state.asStateFlow()

    // Main-thread only.
    private var entries: List<RelayEntry> = emptyList()
    private var content = BatchContent(hasArchive = false)
    private var allParseFailed = false
    private var insights = BatchInsights.EMPTY
    private var sceneSettings: SceneSettings = SceneSettings.makeDefault()
    private var memories: Map<String, GroupMemory> = emptyMap()
    /** The name group memory is kept under: the recognized group, else the chat name. */
    private var groupName: String? = null
    private var pkg: DeliveryPackage? = null
    private var planGeneration = 0
    private var closed = false
    private val binding = SceneBinding(sceneStore)
    /** The kind [onFolderPicked] applies to. */
    private var pickingKind: TargetKind? = null

    init {
        viewModelScope.launch { load() }
    }

    // region Loading

    private suspend fun load() {
        entries = relayStore.entries(batchIds)
        if (entries.size < batchIds.size) {
            // Opened before the relay finished loading (a notification, a cold start).
            runCatching { relayStore.reload() }
            entries = relayStore.entries(batchIds)
        }
        if (entries.isEmpty()) {
            _state.update { it.copy(loading = false, missingBatches = true, batchCount = 0) }
            return
        }
        val summaries = entries.mapNotNull { it.summary }
        allParseFailed = summaries.isNotEmpty() && summaries.size == entries.size && summaries.all { it.parseFailed }
        val allImageEntries = entries.map { e ->
            e.batch.items.isNotEmpty() && e.batch.items.all { DeliveryPlanner.isImage(it.displayName) }
        }
        val hasAnyReadable = entries.indices.any { idx -> entries[idx].summary?.parseFailed != true }
        val allParseableOrImages = entries.indices.all { idx ->
            entries[idx].summary?.parseFailed != true || allImageEntries[idx]
        }
        content = BatchContent(
            // The archive route copies the received files as they are: 「原始文件」.
            hasArchive = entries.all { e -> e.batch.items.isNotEmpty() && e.batch.items.all { it.file.isFile } },
            hasTranscript = hasAnyReadable && allParseableOrImages,
        )
        val batchChatName = entries.firstNotNullOfOrNull { it.batch.chatName }
        val title = summaries.firstOrNull { it.kind == RelaySummary.Kind.CHAT }?.title

        val snapshot = runCatching { preferences.current() }.getOrDefault(Preferences.Snapshot())
        val arranged = withContext(ioDispatcher) {
            snapshot.targets(profiles + runCatching { customProfiles(snapshot.targetOrder) }.getOrDefault(emptyList()))
        }
        val batches = entries.map { it.batch }
        val loaded = withContext(ioDispatcher) {
            val options = arranged.map { TargetOption(it, labels.targetName(it), runCatching { installation(it) }.getOrDefault(Installation.NOT_INSTALLED)) }
            val read = runCatching { BatchInsights.read(batches.flatMap { b -> b.items.map { it.file } }, zone) }
                .getOrDefault(BatchInsights.EMPTY)
            Triple(options, read, sceneStore.current())
        }
        val (options, read, scenes) = loaded
        insights = read
        sceneSettings = scenes.settings
        memories = scenes.memories

        val opening = binding.open(batchChatName, title, sceneSettings, memories, insights.senders)
        val resolution = opening.resolution
        groupName = opening.group.name
        val sceneId = resolution.scene?.id

        val initial = options.firstOrNull { it.id == initialTargetId }
            ?: options.firstOrNull { it.isInstalled }
            ?: options.firstOrNull()
        // One update: no observer sees the panel loaded without its first target.
        _state.update {
            it.copy(
                loading = false,
                batchCount = entries.size,
                chatName = groupName,
                group = opening.group,
                targets = options,
                selectedTargetId = initial?.id,
                preview = Preview.Idle,
                scenes = sceneSettings.enabledScenes.map { s -> SceneOption(s.id, s.name) },
                sceneId = sceneId,
                sceneSource = resolution.source,
                prompt = renderPrompt(sceneId),
            )
        }
        if (initial != null) replan()
    }

    private fun renderPrompt(sceneId: String?): String {
        val scene = sceneSettings.scene(sceneId) ?: return ""
        val memory = groupName?.let { memories[GroupName.normalize(it)] }
        return ScenePrompt.render(scene, memory?.lastSummaryAt, insights.end, zone = zone) ?: ""
    }

    // endregion

    // region Actions

    fun selectTarget(id: String) {
        val current = _state.value
        if (current.loading || current.targets.none { it.id == id }) return
        if (current.selectedTargetId == id) return
        // Idle in the same update, so no observer ever sees the new target with the old plan.
        _state.update {
            it.copy(selectedTargetId = id, formatOverride = null, feedback = null, writeFeedback = null, folder = null, preview = Preview.Idle)
        }
        replan()
    }

    /** Null is 「不带场景」. Re-renders the prompt, replacing any edit (as iOS). */
    fun selectScene(id: String?) {
        val scene = sceneSettings.scene(id)
        _state.update { it.copy(sceneId = scene?.id, prompt = renderPrompt(scene?.id)) }
    }

    fun editPrompt(text: String) {
        _state.update { it.copy(prompt = text) }
    }

    /**
     * One-off format for this delivery; null returns to the target's own.
     * Never written to preferences (that is the settings page's override).
     */
    fun chooseFormat(format: DeliveryFormat?) {
        val target = _state.value.selectedTarget ?: return
        if (_state.value.progress.started) return
        if (format != null && (!target.profile.canChangeFormat || !format.usesIntent)) return
        if (_state.value.formatOverride == format) return
        _state.update { it.copy(formatOverride = format, feedback = null, preview = Preview.Idle) }
        replan()
    }

    /** 「改发原始 ZIP」 / 「改发原始文件」: the iOS `forceArchive`, for this delivery only. */
    fun sendOriginal() = chooseFormat(DeliveryFormat.ARCHIVE)

    fun consumeFeedback() {
        _state.update { it.copy(feedback = null, writeFeedback = null) }
    }

    /**
     * Hands over the next group. [context] should be the panel's Activity.
     * The first group also copies the prompt and records 「已交给 X」.
     */
    fun send(context: Context) {
        val current = _state.value
        if (current.sendBlock == SendBlock.NEEDS_FOLDER && current.folder != null) {
            // The same button: no folder yet (or lost) means pick one first.
            requestFolder()
            return
        }
        if (!current.canSend) return
        // Cleared now, so the last send's feedback is never read as this one's.
        _state.update { it.copy(feedback = null, writeFeedback = null) }
        val writer = current.selectedTarget?.isWriter == true
        viewModelScope.launch { if (writer) writeNote() else sendNext(context) }
    }

    /**
     * 「选择 Obsidian 库 / 文件夹」 (also 「重新选择」 after [WriteFailure.FOLDER_LOST]):
     * raises [DeliverUiState.folderRequest] for the selected writer target.
     */
    fun requestFolder() {
        val target = _state.value.selectedTarget ?: return
        if (!target.isWriter || _state.value.busy) return
        pickingKind = target.profile.kind
        _state.update { it.copy(folderRequest = target.profile.kind) }
    }

    /** The UI has launched the picker for [DeliverUiState.folderRequest]. */
    fun consumeFolderRequest() {
        _state.update { it.copy(folderRequest = null) }
    }

    /** The `OpenDocumentTree` result; null when the user backed out. */
    fun onFolderPicked(uri: Uri?) {
        val kind = pickingKind ?: return
        pickingKind = null
        _state.update { it.copy(folderRequest = null) }
        val store = trees ?: return
        if (uri == null) return
        viewModelScope.launch {
            val status = withContext(ioDispatcher) { runCatching { store.grant(kind, uri) }.getOrDefault(TreeStatus.LOST) }
            if (status != TreeStatus.GRANTED) {
                _state.update { it.copy(writeFeedback = WriteFeedback.Failed(WriteFailure.NOT_GRANTED)) }
            }
            if (_state.value.selectedTarget?.profile?.kind == kind) refreshFolder(kind, planGeneration)
        }
    }

    /**
     * 「这是哪个群」: an existing group from [GroupState.known] or any name.
     * Preselects that group's bound / last scene when it has one.
     */
    fun chooseGroup(displayName: String) {
        if (_state.value.loading || _state.value.delivered) return
        val opening = binding.choose(displayName, sceneSettings, memories) ?: return
        applyGroup(opening)
    }

    /** 「新建群」: like [chooseGroup], and the group is remembered with this batch's speakers right away. */
    fun createGroup(displayName: String) {
        if (_state.value.loading || _state.value.delivered) return
        val opening = binding.choose(displayName, sceneSettings, memories) ?: return
        val name = opening.group.name ?: return
        applyGroup(opening)
        viewModelScope.launch {
            val updated = withContext(ioDispatcher) { binding.create(name, insights.senders) }
            memories = updated
            _state.update { it.copy(group = it.group.copy(known = binding.known(updated))) }
        }
    }

    /**
     * 「以后这个群用这个场景」: binds the selected scene (none unbinds) to the
     * group, with this batch's speakers, so the next batch from it is
     * preselected by fingerprint.
     */
    fun bindSceneToGroup() {
        val name = groupName ?: return
        val sceneId = _state.value.sceneId
        viewModelScope.launch {
            val updated = withContext(ioDispatcher) { binding.bind(name, sceneId, insights.senders) }
            memories = updated
            _state.update {
                it.copy(
                    group = it.group.copy(known = binding.known(updated)),
                    sceneSource = if (sceneId != null && it.sceneId == sceneId) SceneMatchSource.BINDING else it.sceneSource,
                )
            }
        }
    }

    private fun applyGroup(opening: SceneBinding.Opening) {
        groupName = opening.group.name
        val resolution: SceneResolution = opening.resolution
        val scene = resolution.scene
        _state.update {
            val sceneId = scene?.id ?: it.sceneId
            it.copy(
                chatName = groupName,
                group = opening.group,
                sceneId = sceneId,
                sceneSource = if (scene != null) resolution.source else it.sceneSource,
                prompt = if (scene != null) renderPrompt(sceneId) else it.prompt,
            )
        }
    }

    /** Closing the panel: drops a package nothing was sent from. */
    fun close() {
        closed = true
        discardUnsent()
    }

    override fun onCleared() {
        discardUnsent()
    }

    // endregion

    // region Planning

    private fun effectiveChoice(profile: TargetProfile, override: DeliveryFormat?): FormatChoice? {
        val forced = override ?: if (allParseFailed && profile.canChangeFormat) DeliveryFormat.ARCHIVE else null
        return FormatSelection.select(profile, content, forced)
    }

    private fun canSendOriginal(profile: TargetProfile, format: DeliveryFormat?): Boolean =
        profile.canChangeFormat && format != DeliveryFormat.ARCHIVE && FormatSelection.feasible(DeliveryFormat.ARCHIVE, content)

    private fun replan() {
        discardUnsent()
        pkg = null
        val generation = ++planGeneration
        val state = _state.value
        val target = state.selectedTarget ?: return
        val profile = target.profile
        val choice = effectiveChoice(profile, state.formatOverride)
        if (choice == null) {
            val reason = if (!content.hasTranscript) PlanFailure.NO_TRANSCRIPT else PlanFailure.NO_FORMAT
            _state.update {
                it.copy(formatChoice = null, preview = Preview.Failed(reason, canSendOriginal(profile, null)), progress = Progress())
            }
            return
        }
        if (profile.isWriter || !choice.format.usesIntent) {
            _state.update {
                it.copy(formatChoice = choice, preview = Preview.NeedsFolder(profile.kind), folder = null, progress = Progress(0, 1))
            }
            refreshFolder(profile.kind, generation)
            return
        }
        _state.update { it.copy(formatChoice = choice, preview = Preview.Planning, progress = Progress()) }
        val batches = entries.map { it.batch }
        viewModelScope.launch {
            val result = withContext(ioDispatcher) {
                runCatching {
                    val dir = newWorkDirectory()
                    DeliveryPlanner.plan(PlanRequest(batches, profile, prompt = null, format = choice.format, zone = zone), dir)
                }
            }
            if (generation != planGeneration || closed) {
                result.getOrNull()?.let { stale -> withContext(ioDispatcher) { stale.workDirectory.deleteRecursively() } }
                return@launch
            }
            result.fold(
                onSuccess = { planned ->
                    val total = if (planned.shares.isEmpty() && planned.inlineText != null) 1 else planned.shares.size
                    if (total == 0) {
                        withContext(ioDispatcher) { planned.workDirectory.deleteRecursively() }
                        _state.update { it.copy(preview = Preview.Failed(PlanFailure.NO_FORMAT, canSendOriginal(profile, choice.format))) }
                        return@fold
                    }
                    pkg = planned
                    _state.update {
                        it.copy(
                            preview = Preview.Ready(
                                format = planned.format,
                                groups = planned.shares,
                                omitted = planned.omitted,
                                inlineText = planned.inlineText != null,
                                inlineFellBackToFile = planned.inlineFellBackToFile,
                            ),
                            progress = Progress(0, total),
                        )
                    }
                },
                onFailure = { error ->
                    val failure = when ((error as? DeliveryPlanException)?.reason) {
                        DeliveryPlanException.Reason.NO_ARCHIVE -> PlanFailure.NO_TRANSCRIPT
                        DeliveryPlanException.Reason.UNSUPPORTED_FORMAT -> PlanFailure.NO_FORMAT
                        null -> PlanFailure.IO
                    }
                    val original = failure != PlanFailure.IO && canSendOriginal(profile, choice.format)
                    _state.update { it.copy(preview = Preview.Failed(failure, original)) }
                },
            )
        }
    }

    /** Checks the SAF root for [kind] off the main thread; stale results are dropped. */
    private fun refreshFolder(kind: TargetKind, generation: Int) {
        if (kind != TargetKind.VAULT && kind != TargetKind.FOLDER) {
            _state.update { it.copy(folder = FolderState(kind, TreeStatus.NOT_CHOSEN, null, NoteDelivery.DEFAULT_FOLDER)) }
            return
        }
        viewModelScope.launch {
            val folder = withContext(ioDispatcher) { folderState(kind) }
            if (generation != planGeneration || _state.value.selectedTarget?.profile?.kind != kind) return@launch
            _state.update { it.copy(folder = folder) }
        }
    }

    /** Blocking. */
    private fun folderState(kind: TargetKind): FolderState {
        val store = trees ?: return FolderState(kind, TreeStatus.NOT_CHOSEN, null, NoteDelivery.DEFAULT_FOLDER)
        return runCatching {
            val status = store.status(kind)
            FolderState(kind, status, if (status == TreeStatus.NOT_CHOSEN) null else store.folderName(kind), store.root(kind).effectiveSubfolder)
        }.getOrDefault(FolderState(kind, TreeStatus.LOST, null, NoteDelivery.DEFAULT_FOLDER))
    }

    /** A package that has handed out nothing yet can go; one a target may be reading stays. */
    private fun discardUnsent() {
        val unsent = pkg?.takeIf { !_state.value.progress.started } ?: return
        pkg = null
        unsent.workDirectory.deleteRecursively()
    }

    // endregion

    // region Sending

    private suspend fun sendNext(context: Context) {
        val state = _state.value
        if (!state.canSend) return
        val target = state.selectedTarget ?: return
        val planned = pkg ?: return
        val profile = target.profile
        val index = state.progress.sent
        val total = state.progress.total
        _state.update { it.copy(busy = true, feedback = null) }

        if (index == 0 && collectionId != null && relayStore.beginCollectionDelivery(collectionId) == null) {
            _state.update { it.copy(busy = false, feedback = SendFeedback.CollectionUnavailable) }
            return
        }

        val prompt = state.prompt.trim()
        val first = index == 0
        val inlineToClipboard = first && planned.inlineText != null && profile.dropsSharedText
        val clipboardText = if (first) {
            listOfNotNull(
                prompt.takeIf { it.isNotEmpty() },
                planned.inlineText?.takeIf { inlineToClipboard },
            ).joinToString("\n\n").ifEmpty { null }
        } else {
            null
        }
        val clipboard = clipboardText?.let { copyPrompt(it) }
        val promptInExtra = first && prompt.isNotEmpty() && profile.promptChannel != PromptChannel.CLIPBOARD
        val text = if (first) {
            listOfNotNull(prompt.takeIf { promptInExtra }, planned.inlineText).joinToString("\n\n").ifEmpty { null }
        } else {
            null
        }
        val request = DeliveryRequest(
            files = planned.shares.getOrNull(index).orEmpty().map { OutgoingFile(it.file, it.mimeType) },
            text = text,
            chooserTitle = target.name,
        )

        when (val result = dispatch.dispatch(context, request, profile)) {
            is DispatchResult.Sent -> {
                val copied = clipboard is PromptClipboard.Result.Copied
                val route = when {
                    !first || prompt.isEmpty() -> PromptRoute.NONE
                    promptInExtra && result.textAttached -> if (copied) PromptRoute.BOTH else PromptRoute.EXTRA_TEXT
                    else -> PromptRoute.CLIPBOARD
                }
                val feedback = SendFeedback.Sent(
                    group = index + 1,
                    total = total,
                    route = result.route,
                    prompt = route,
                    clipboard = clipboard,
                    hint = profile.sendHint(hasPrompt = first && (prompt.isNotEmpty() || inlineToClipboard), viaChooser = result.viaChooser),
                    textDropped = text != null && !result.textAttached,
                )
                _state.update { it.copy(progress = it.progress.copy(sent = index + 1), feedback = feedback) }
                if (first) record(target, labels.deliveredDetail(planned.format, result))
                _state.update { it.copy(busy = false, delivered = it.delivered || first) }
            }
            is DispatchResult.NotInstalled -> failed(target, index, SendFeedback.NotInstalled(result.packageNames), null)
            is DispatchResult.Rejected -> failed(target, index, SendFeedback.Rejected(result.reason), null)
            is DispatchResult.LaunchFailed ->
                failed(target, index, SendFeedback.LaunchFailed(result.message), result.message ?: "launch failed")
        }
    }

    /** Obsidian / folder: `NoteDelivery.deliver` into the granted root, then 「已交给 X」. */
    private suspend fun writeNote() {
        val state = _state.value
        if (!state.canSend) return
        val target = state.selectedTarget ?: return
        val kind = target.profile.kind
        val store = trees ?: return
        _state.update { it.copy(busy = true, feedback = null, writeFeedback = null) }

        if (collectionId != null && relayStore.beginCollectionDelivery(collectionId) == null) {
            _state.update { it.copy(busy = false, feedback = SendFeedback.CollectionUnavailable) }
            return
        }
        val scene = sceneSettings.scene(state.sceneId)
        val noteChatName = entries.firstNotNullOfOrNull { it.batch.chatName } ?: state.group.noteChatName
        val sources = entries.flatMap { e -> e.batch.items.map { it.file } }
        val result = withContext(ioDispatcher) {
            runCatching {
                val writer = store.writer(kind) ?: throw NoteDeliveryException(NoteDeliveryException.Reason.INVALID_FOLDER)
                NoteDelivery.deliver(
                    sources = sources,
                    tree = writer,
                    subfolder = store.root(kind).subfolder,
                    chatName = noteChatName,
                    sceneName = scene?.name,
                    zone = zone,
                )
            }
        }
        result.fold(
            onSuccess = { notes ->
                val folderName = _state.value.folder?.folderName
                _state.update {
                    it.copy(progress = it.progress.copy(sent = 1, total = 1), writeFeedback = WriteFeedback.Saved(notes, folderName))
                }
                val note = notes.firstOrNull { it.endsWith(".md") }?.substringAfterLast('/')
                record(target, note ?: target.name)
                _state.update { it.copy(busy = false, delivered = true) }
            },
            onFailure = { error ->
                // A revoked grant can surface as any IO error: ask the store, not the exception.
                val folder = withContext(ioDispatcher) { folderState(kind) }
                val reason = when {
                    folder.status != TreeStatus.GRANTED -> WriteFailure.FOLDER_LOST
                    error is NoteDeliveryException -> when (error.reason) {
                        NoteDeliveryException.Reason.NOT_CONFIGURED,
                        NoteDeliveryException.Reason.INVALID_FOLDER -> WriteFailure.FOLDER_LOST
                        NoteDeliveryException.Reason.UNREADABLE_ARCHIVE,
                        NoteDeliveryException.Reason.INVALID_SOURCE -> WriteFailure.UNREADABLE
                        NoteDeliveryException.Reason.CLEANUP_FAILED -> WriteFailure.CLEANUP_FAILED
                    }
                    else -> WriteFailure.IO
                }
                collectionId?.let {
                    relayStore.finishCollectionDelivery(it, false, target.name, labels.collectionCancelled(), scene?.name)
                }
                _state.update {
                    it.copy(
                        busy = false,
                        folder = if (it.selectedTarget?.profile?.kind == kind) folder else it.folder,
                        writeFeedback = WriteFeedback.Failed(reason, error.message),
                    )
                }
            },
        )
    }

    private suspend fun failed(target: TargetOption, index: Int, feedback: SendFeedback, historyDetail: String?) {
        _state.update { state ->
            val targets = if (feedback is SendFeedback.NotInstalled) {
                // Uninstalled since the panel opened: grey the tile out now.
                state.targets.map { if (it.id == target.id) it.copy(installation = Installation.NOT_INSTALLED) else it }
            } else {
                state.targets
            }
            state.copy(feedback = feedback, targets = targets)
        }
        if (index == 0) {
            collectionId?.let {
                relayStore.finishCollectionDelivery(it, false, target.name, labels.collectionCancelled(), sceneName())
            }
            // Only a real launch failure goes into history; nothing left the app otherwise.
            if (historyDetail != null) relayStore.markFailed(batchIds, target.name, historyDetail)
        }
        _state.update { it.copy(busy = false) }
    }

    private fun sceneName(): String? = sceneSettings.scene(_state.value.sceneId)?.name

    /** iOS `recordDelivery`: history, collection, group memory, last target. */
    private suspend fun record(target: TargetOption, detail: String?) {
        val scene = sceneSettings.scene(_state.value.sceneId)
        relayStore.markDelivered(
            ids = entries.map { it.id },
            targetName = target.name,
            detail = detail,
            // A summary title is not a chat name: kept out of state.json so it is never read back as one.
            chatName = _state.value.group.name.takeUnless { _state.value.group.needsChoice },
            sceneId = scene?.id,
            sceneName = scene?.name,
        )
        collectionId?.let {
            relayStore.finishCollectionDelivery(it, true, target.name, labels.collectionDelivered(), scene?.name)
        }
        // A4.3: the group's memory advances (last scene, summary boundary, speakers).
        val name = groupName
        if (scene != null && name != null) {
            memories = withContext(ioDispatcher) { binding.advance(name, scene.id, insights.senders, insights.end) }
        }
        runCatching { preferences.setLastTarget(target.id) }
    }

    // endregion

    companion object {
        /** For `viewModel { DeliverViewModel.create(container, batchIds) }`; unparsable ids are ignored. */
        fun create(
            container: AppContainer,
            batchIds: List<String>,
            collectionId: UUID? = null,
            initialTargetId: String? = null,
        ): DeliverViewModel {
            val context = container.appContext
            return DeliverViewModel(
                batchIds = batchIds.mapNotNull { runCatching { UUID.fromString(it) }.getOrNull() },
                relayStore = container.relayStore,
                preferences = container.preferences,
                sceneStore = container.sceneStore,
                dispatch = container.dispatch,
                copyPrompt = container.promptClipboard::copy,
                installation = { Installation.of(container.targetResolver.resolve(it)) },
                newWorkDirectory = { ShareFileProvider.newDeliveryDir(context, UUID.randomUUID().toString()) },
                labels = ResourceDeliverLabels(context),
                collectionId = collectionId,
                initialTargetId = initialTargetId,
                trees = container.treeStore,
                customProfiles = { order -> TargetsViewModel.customProfiles(order, container.targetResolver::customSpec) },
            )
        }
    }
}
