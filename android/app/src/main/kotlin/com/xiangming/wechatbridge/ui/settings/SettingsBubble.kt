package com.xiangming.wechatbridge.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.bubble.BubbleService
import com.xiangming.wechatbridge.bubble.BubbleToggle
import com.xiangming.wechatbridge.bubble.OverlayPermission
import com.xiangming.wechatbridge.fill.FillAccess
import com.xiangming.wechatbridge.ui.theme.AppIcons
import com.xiangming.wechatbridge.ui.theme.LocalAppColors

/**
 * 「悬浮球」与「一键填入（无障碍）」：作为核心能力分组卡片内的两项，行间用细线分隔。
 */
@Composable
internal fun BubbleSettingsBlock() {
    val context = LocalContext.current
    val settings = (context.applicationContext as App).container.bubbleSettings
    val enabled by settings.enabled.collectAsStateWithLifecycle()
    val autoHideWhenEmpty by settings.autoHideWhenEmpty.collectAsStateWithLifecycle()
    val zeroOverlayMode by settings.zeroOverlayMode.collectAsStateWithLifecycle()
    var awaiting by rememberSaveable { mutableStateOf(false) }
    var denied by rememberSaveable { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val canDraw = remember(tick) { OverlayPermission.canDraw(context) }
    val appColors = LocalAppColors.current

    fun apply(action: BubbleToggle.Action?, launch: () -> Unit) {
        when (action) {
            BubbleToggle.Action.ENABLE -> {
                awaiting = false
                denied = false
                settings.setEnabled(true)
                BubbleService.sync(context)
            }
            BubbleToggle.Action.DISABLE -> {
                awaiting = false
                denied = false
                settings.setEnabled(false)
                BubbleService.sync(context)
            }
            BubbleToggle.Action.REQUEST_PERMISSION -> {
                awaiting = true
                launch()
            }
            null -> Unit
        }
    }

    val permissionPage = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        tick++
        val now = OverlayPermission.canDraw(context)
        val action = BubbleToggle.onReturn(awaiting, now)
        if (action == null && awaiting) {
            awaiting = false
            denied = true
        }
        apply(action) {}
    }
    val openPermissionPage = { runCatching { permissionPage.launch(OverlayPermission.settingsIntent(context)) } }

    // Some ROMs return without a result; resuming re-checks too.
    LifecycleResumeEffect(Unit) {
        tick++
        apply(BubbleToggle.onReturn(awaiting, OverlayPermission.canDraw(context))) {}
        onPauseOrDispose {}
    }

    val checked = enabled && canDraw
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = checked, role = Role.Switch) { on ->
                    apply(BubbleToggle.onSwitch(on, OverlayPermission.canDraw(context))) { openPermissionPage() }
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (checked) appColors.surfaceTint else appColors.surfaceSub),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.NavRelay,
                    contentDescription = null,
                    tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(R.string.bubble_settings_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.bubble_settings_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = checked, onCheckedChange = null)
        }
        val status = when {
            enabled && !canDraw -> R.string.bubble_settings_permission_missing
            denied -> R.string.bubble_settings_permission_denied
            !canDraw -> R.string.bubble_settings_permission_needed
            else -> null
        }
        status?.let {
            val problem = it != R.string.bubble_settings_permission_needed
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodySmall,
                color = if (problem) MaterialTheme.colorScheme.error else appColors.onSurfaceMuted,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            if (problem) {
                OutlinedButton(
                    onClick = {
                        awaiting = true
                        openPermissionPage()
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                ) { Text(stringResource(R.string.bubble_settings_grant)) }
            }
        }
        if (OverlayPermission.isXiaomi) {
            Text(
                stringResource(R.string.bubble_settings_xiaomi_hint),
                style = MaterialTheme.typography.bodySmall,
                color = appColors.onSurfaceMuted,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            OutlinedButton(
                onClick = { OverlayPermission.openXiaomiPermissions(context) },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            ) { Text(stringResource(R.string.bubble_settings_xiaomi_open)) }
        }
        if (checked) {
            BubbleSubToggleRow(
                title = stringResource(R.string.bubble_settings_auto_hide_title),
                summary = stringResource(R.string.bubble_settings_auto_hide_summary),
                checked = autoHideWhenEmpty,
                enabled = !zeroOverlayMode,
                onCheckedChange = { settings.setAutoHideWhenEmpty(it) },
            )
            BubbleSubToggleRow(
                title = stringResource(R.string.bubble_settings_zero_overlay_title),
                summary = stringResource(R.string.bubble_settings_zero_overlay_summary),
                checked = zeroOverlayMode,
                enabled = true,
                onCheckedChange = { settings.setZeroOverlayMode(it) },
            )
            Text(
                stringResource(R.string.bubble_settings_notification_hint),
                style = MaterialTheme.typography.bodySmall,
                color = appColors.onSurfaceMuted,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            thickness = 0.75.dp,
            color = appColors.subtleDivider,
        )

        FillSettingsBlock()
    }
}

@Composable
private fun BubbleSubToggleRow(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(start = 24.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

/**
 * 「一键填入（无障碍）」：图标使用 AppIcons.FillInput，状态使用轻盈徽章胶囊。
 */
@Composable
private fun FillSettingsBlock() {
    val context = LocalContext.current
    val appColors = LocalAppColors.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose {}
    }
    val state = remember(tick) { FillAccess.state(context) }
    val isReady = state == FillAccess.State.READY
    val isNotRunning = state == FillAccess.State.NOT_RUNNING

    val badgeBg = when {
        isReady -> appColors.surfaceTint
        isNotRunning -> MaterialTheme.colorScheme.error.copy(alpha = 0.12f)
        else -> appColors.surfaceSub
    }
    val badgeFg = when {
        isReady -> MaterialTheme.colorScheme.primary
        isNotRunning -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isReady) appColors.surfaceTint else appColors.surfaceSub),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.FillInput,
                    contentDescription = null,
                    tint = if (isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(R.string.fill_settings_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.fill_settings_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(badgeBg)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    stringResource(if (state == FillAccess.State.OFF) R.string.fill_settings_off else R.string.fill_settings_on),
                    style = MaterialTheme.typography.labelMedium,
                    color = badgeFg,
                )
            }
        }
        if (isNotRunning) {
            Text(
                stringResource(R.string.fill_settings_not_running),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
        }
        if (!isReady) {
            if (FillAccess.mayBeRestricted) {
                Text(
                    stringResource(R.string.fill_guide_restricted),
                    style = MaterialTheme.typography.bodySmall,
                    color = appColors.onSurfaceMuted,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            ) {
                OutlinedButton(
                    onClick = { FillAccess.openAccessibilitySettings(context) },
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(stringResource(R.string.fill_guide_open_settings))
                }
                if (FillAccess.mayBeRestricted) {
                    OutlinedButton(
                        onClick = { FillAccess.openAppDetails(context) },
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text(stringResource(R.string.fill_guide_open_details))
                    }
                }
            }
        }
        if (OverlayPermission.isXiaomi) {
            Text(
                stringResource(R.string.fill_settings_xiaomi_hint),
                style = MaterialTheme.typography.bodySmall,
                color = appColors.onSurfaceMuted,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            )
        }
    }
}
