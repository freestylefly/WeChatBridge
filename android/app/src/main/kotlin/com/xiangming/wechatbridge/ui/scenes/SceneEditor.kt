package com.xiangming.wechatbridge.ui.scenes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.core.scene.AgentId
import com.xiangming.wechatbridge.ui.theme.LocalAppColors

/** 编辑 / 新建场景。官方场景只读，只能复制成自己的。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SceneEditor(
    draft: SceneDraft,
    onChange: ((SceneDraft) -> SceneDraft) -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val readOnly = draft.isOfficial
    val appColors = LocalAppColors.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
                title = {
                    Text(
                        if (draft.isNew) stringResource(R.string.scenes_editor_title_new) else draft.name,
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                        )
                    }
                },
                actions = {
                    if (!readOnly) {
                        TextButton(onClick = onSave, enabled = draft.canSave) {
                            Text(stringResource(R.string.scenes_editor_save))
                        }
                    }
                },
            )
        },
        modifier = Modifier.fillMaxSize(),
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (readOnly) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = appColors.surfaceTint,
                    border = BorderStroke(1.dp, appColors.surfaceTintBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            stringResource(R.string.scenes_editor_official_note),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Button(
                            onClick = onCopy,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(stringResource(R.string.scenes_editor_copy))
                        }
                    }
                }
            }

            GroupedCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = { v -> onChange { it.copy(name = v) } },
                        label = { Text(stringResource(R.string.scenes_editor_name)) },
                        placeholder = { Text(stringResource(R.string.scenes_editor_name_hint)) },
                        singleLine = true,
                        readOnly = readOnly,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draft.summary,
                        onValueChange = { v -> onChange { it.copy(summary = v) } },
                        label = { Text(stringResource(R.string.scenes_editor_summary)) },
                        readOnly = readOnly,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = draft.instruction,
                        onValueChange = { v -> onChange { it.copy(instruction = v) } },
                        label = { Text(stringResource(R.string.scenes_editor_instruction)) },
                        readOnly = readOnly,
                        minLines = 5,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                    )
                    OutlinedTextField(
                        value = draft.outputSpec,
                        onValueChange = { v -> onChange { it.copy(outputSpec = v) } },
                        label = { Text(stringResource(R.string.scenes_editor_output_spec)) },
                        readOnly = readOnly,
                        minLines = 4,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp),
                    )
                    OutlinedTextField(
                        value = draft.keywords,
                        onValueChange = { v -> onChange { it.copy(keywords = v) } },
                        label = { Text(stringResource(R.string.scenes_editor_keywords)) },
                        placeholder = { Text(stringResource(R.string.scenes_editor_keywords_hint)) },
                        supportingText = { Text(stringResource(R.string.scenes_editor_keywords_footer)) },
                        readOnly = readOnly,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            GroupedCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.scenes_editor_targets), style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (agent in AgentId.allCases) {
                            val selected = agent in draft.agents
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (!readOnly) {
                                        onChange { it.copy(agents = if (selected) it.agents - agent else it.agents + agent) }
                                    }
                                },
                                label = { Text(agentLabel(agent)) },
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.scenes_editor_targets_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = appColors.onSurfaceMuted,
                    )
                }
            }
        }
    }
}
