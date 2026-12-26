package com.xiangming.wechatbridge.ui.deliver

import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.scene.SceneMatchSource
import com.xiangming.wechatbridge.deliver.DeliverUiState
import com.xiangming.wechatbridge.deliver.FolderState
import com.xiangming.wechatbridge.deliver.WriteFailure
import com.xiangming.wechatbridge.deliver.WriteFeedback
import com.xiangming.wechatbridge.saf.TreeStatus
import com.xiangming.wechatbridge.ui.theme.KindNoteColor
import com.xiangming.wechatbridge.ui.theme.LocalAppColors
import com.xiangming.wechatbridge.ui.theme.pressScale

/** Obsidian / 文件夹：柔和保存路径预览卡，没选或失效时引导「选择 / 重新选择」。 */
@Composable
internal fun FolderRow(folder: FolderState?, onPickFolder: () -> Unit) {
    if (folder == null) return
    val appColors = LocalAppColors.current
    val interactionSource = remember { MutableInteractionSource() }

    val iconBg = when (folder.status) {
        TreeStatus.GRANTED -> appColors.surfaceTint
        TreeStatus.NOT_CHOSEN -> KindNoteColor.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
    }
    val iconTint = when (folder.status) {
        TreeStatus.GRANTED -> MaterialTheme.colorScheme.primary
        TreeStatus.NOT_CHOSEN -> KindNoteColor
        else -> MaterialTheme.colorScheme.error
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = appColors.surfaceSub,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = FolderIcon,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = iconTint,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.deliver_folder_save_path),
                        style = MaterialTheme.typography.labelSmall,
                        color = appColors.onSurfaceMuted,
                    )
                    when (folder.status) {
                        TreeStatus.GRANTED -> Text(
                            text = stringResource(
                                R.string.deliver_folder_granted,
                                folder.folderName.orEmpty(),
                                folder.subfolder,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TreeStatus.NOT_CHOSEN -> Text(
                            text = stringResource(
                                if (folder.kind == TargetKind.VAULT) R.string.deliver_folder_not_chosen_vault
                                else R.string.deliver_folder_not_chosen_folder,
                                folder.subfolder,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else -> Text(
                            text = stringResource(R.string.deliver_folder_lost),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (folder.status == TreeStatus.GRANTED) {
                    Spacer(Modifier.width(8.dp))
                    TextButton(
                        onClick = onPickFolder,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.deliver_folder_rechoose),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            if (folder.status != TreeStatus.GRANTED) {
                OutlinedButton(
                    onClick = onPickFolder,
                    interactionSource = interactionSource,
                    shape = RoundedCornerShape(11.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .pressScale(interactionSource),
                ) {
                    Text(
                        text = stringResource(
                            if (folder.status == TreeStatus.NOT_CHOSEN) R.string.deliver_folder_choose
                            else R.string.deliver_folder_rechoose,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

/** 群识别条：紧贴场景胶囊上方，认出的群名 + 绑定快捷入口；认不出时给紧凑「选择群 / 新建群」。 */
@Composable
internal fun GroupRow(
    state: DeliverUiState,
    onChooseGroup: (String) -> Unit,
    onCreateGroup: (String) -> Unit,
    onBindScene: () -> Unit,
) {
    val appColors = LocalAppColors.current
    val group = state.group
    var menuOpen by remember { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (group.needsChoice || group.name == null) {
                stringResource(R.string.deliver_group_unknown)
            } else {
                stringResource(R.string.deliver_group_label, group.name)
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (group.needsChoice) {
                if (group.known.isNotEmpty()) {
                    Box {
                        CompactActionLink(
                            text = stringResource(R.string.deliver_group_choose),
                            onClick = { menuOpen = true },
                        )
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            group.known.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.displayName) },
                                    onClick = {
                                        menuOpen = false
                                        onChooseGroup(option.displayName)
                                    },
                                )
                            }
                        }
                    }
                }
                CompactActionLink(
                    text = stringResource(R.string.deliver_group_create),
                    onClick = { creating = true },
                )
            } else if (group.name != null && state.sceneId != null) {
                if (state.sceneSource == SceneMatchSource.BINDING) {
                    Text(
                        text = stringResource(R.string.deliver_group_bound),
                        style = MaterialTheme.typography.labelSmall,
                        color = appColors.onSurfaceMuted,
                    )
                } else {
                    CompactActionLink(
                        text = stringResource(R.string.deliver_group_bind),
                        onClick = onBindScene,
                    )
                }
            }
        }
    }

    if (creating) {
        var name by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.deliver_group_create_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    label = { Text(stringResource(R.string.deliver_group_name_hint)) },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        creating = false
                        onCreateGroup(name.trim())
                    },
                ) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { creating = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
}

@Composable
private fun CompactActionLink(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    )
}

internal fun writeFeedbackMessage(resources: Resources, feedback: WriteFeedback): String = when (feedback) {
    is WriteFeedback.Saved -> resources.getString(
        R.string.deliver_write_saved,
        feedback.notes.size,
        feedback.notes.joinToString("、"),
    )
    is WriteFeedback.Failed -> when (feedback.reason) {
        WriteFailure.FOLDER_LOST -> resources.getString(R.string.deliver_write_failed_lost)
        WriteFailure.NOT_GRANTED -> resources.getString(R.string.deliver_write_failed_not_granted)
        WriteFailure.UNREADABLE -> resources.getString(R.string.deliver_write_failed_unreadable)
        WriteFailure.CLEANUP_FAILED -> resources.getString(R.string.deliver_write_failed_cleanup)
        WriteFailure.IO -> feedback.message?.let { resources.getString(R.string.deliver_write_failed_io, it) }
            ?: resources.getString(R.string.deliver_write_failed_io_unknown)
    }
}
