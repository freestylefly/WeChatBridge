package com.xiangming.wechatbridge.ui.deliver

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.deliver.DeliverViewModel
import com.xiangming.wechatbridge.deliver.SendFeedback
import kotlinx.coroutines.launch
import com.xiangming.wechatbridge.LocalInitialTargetId

/** 投递面板。参数签名由 AppNav 固定。 */
@Composable
fun DeliverScreen(
    batchIds: List<String>,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val container = (context.applicationContext as App).container
    // 「投给上次目标」从收据卡进来时预选那个目标（AppNav 经 LocalInitialTargetId 提供）。
    val initialTargetId = LocalInitialTargetId.current
    val viewModel = viewModel {
        // 投的正好是某个收集的全部批次时，带上它的 id：投完标记为已投递，常驻通知随之消失。
        val ids = batchIds.mapNotNull { runCatching { java.util.UUID.fromString(it) }.getOrNull() }
        val collectionId = ids.firstOrNull()
            ?.let { container.relayStore.collectionContaining(it) }
            ?.takeIf { it.batchIDs.toSet() == ids.toSet() }
            ?.id
        DeliverViewModel.create(container, batchIds, collectionId = collectionId, initialTargetId = initialTargetId)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = context.resources
    // 发送要 Activity 的上下文：不带 NEW_TASK，对方在同一任务栈里打开。
    val activity = remember(context) { context.findActivity() }

    // 一次性提示：显示完（或被下一次操作顶掉）后清掉，不会重复弹。
    val feedback = state.feedback
    val targetName = state.selectedTarget?.name.orEmpty()
    LaunchedEffect(feedback) {
        if (feedback == null) return@LaunchedEffect
        val message = feedbackMessage(resources, feedback, targetName)
        val long = feedback !is SendFeedback.Sent || message.contains('\n')
        snackbarHostState.showSnackbar(message, duration = if (long) SnackbarDuration.Long else SnackbarDuration.Short)
        viewModel.consumeFeedback()
    }

    // Obsidian / 文件夹写入的结果，同样一次性提示。
    val writeFeedback = state.writeFeedback
    LaunchedEffect(writeFeedback) {
        if (writeFeedback == null) return@LaunchedEffect
        snackbarHostState.showSnackbar(writeFeedbackMessage(resources, writeFeedback), duration = SnackbarDuration.Long)
        viewModel.consumeFeedback()
    }

    // 选 Obsidian 库 / 文件夹：ViewModel 发出请求，这里启动系统目录选择器，结果交回去。
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        viewModel.onFolderPicked(uri)
    }
    val folderRequest = state.folderRequest
    LaunchedEffect(folderRequest) {
        if (folderRequest == null) return@LaunchedEffect
        viewModel.consumeFolderRequest()
        runCatching { folderPicker.launch(null) }.onFailure { viewModel.onFolderPicked(null) }
    }

    val leave = {
        viewModel.close()
        onBack()
    }
    BackHandler(onBack = leave)

    DeliverContent(
        state = state,
        snackbarHostState = snackbarHostState,
        onBack = leave,
        onDone = {
            viewModel.close()
            onDone()
        },
        onSelectTarget = { viewModel.selectTarget(it.id) },
        onUnavailableTarget = { option ->
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(resources.getString(R.string.deliver_target_not_installed, option.name))
            }
        },
        onSelectScene = viewModel::selectScene,
        onEditPrompt = viewModel::editPrompt,
        onChooseFormat = viewModel::chooseFormat,
        onSendOriginal = viewModel::sendOriginal,
        onSend = { viewModel.send(activity ?: context) },
        onPickFolder = viewModel::requestFolder,
        onChooseGroup = viewModel::chooseGroup,
        onCreateGroup = viewModel::createGroup,
        onBindScene = viewModel::bindSceneToGroup,
    )
}

private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
