package com.xiangming.wechatbridge.ui.drop

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xiangming.wechatbridge.R
import com.xiangming.wechatbridge.receive.DropClips
import com.xiangming.wechatbridge.receive.DropDestination
import com.xiangming.wechatbridge.receive.DropPermissions
import com.xiangming.wechatbridge.receive.DropReceiver
import com.xiangming.wechatbridge.receive.DropResult
import com.xiangming.wechatbridge.receive.message
import com.xiangming.wechatbridge.ui.theme.WeChatBridgeTheme

/** What a screen needs to take drops: the Activity's queue and its permission source. */
class DropHost(
    val receiver: DropReceiver,
    val permissions: DropPermissions,
    /** The Activity: the clip's URIs are resolved against it. */
    val context: Context,
)

/** Provided by MainActivity; null in previews (the screen then takes no drops). */
val LocalDropHost = staticCompositionLocalOf<DropHost?> { null }

/**
 * Lets another app's files, images, text and links be dropped on [content]
 * (small window, split screen, free-form). While a drag hovers it shows
 * 「松手存入中转站」 / 「松手加入这个收集」; a drop is read and queued at once
 * (the grant only exists inside the drop callback), then saved in the background.
 */
@Composable
fun DropTargetBox(
    destination: DropDestination,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val host = LocalDropHost.current
    if (host == null) {
        Box(modifier, content = content)
        return
    }
    val hovering = remember { mutableStateOf(false) }
    val pending by host.receiver.pending.collectAsStateWithLifecycle()
    val target = remember(host, destination) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                hovering.value = false
                val dragEvent = event.toAndroidDragEvent()
                val clip = dragEvent.clipData ?: return false
                // Must be asked for here, with this event: afterwards the URIs are no longer ours to read.
                val grant = host.permissions.request(dragEvent)
                val items = runCatching { DropClips.items(host.context, clip) }.getOrDefault(emptyList())
                host.receiver.drop(items, grant, destination)
                return true
            }

            override fun onEntered(event: DragAndDropEvent) {
                hovering.value = true
            }

            override fun onExited(event: DragAndDropEvent) {
                hovering.value = false
            }

            override fun onEnded(event: DragAndDropEvent) {
                hovering.value = false
            }
        }
    }
    Box(
        modifier = modifier.dragAndDropTarget(
            shouldStartDragAndDrop = { event -> DropClips.accepts(event.mimeTypes()) },
            target = target,
        ),
    ) {
        content()
        if (pending > 0) {
            val saving = stringResource(R.string.drop_saving)
            LinearProgressIndicator(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = saving },
            )
        }
        AnimatedVisibility(visible = hovering.value, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            DropOverlay(destination)
        }
    }
}

@Composable
private fun DropOverlay(destination: DropDestination) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface.copy(alpha = 0.9f))
            .safeDrawingPadding()
            .padding(12.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.primaryContainer.copy(alpha = 0.55f), RoundedCornerShape(24.dp))
                .border(2.dp, colors.primary, RoundedCornerShape(24.dp))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        ) {
            Icon(Icons.Filled.AddCircle, contentDescription = null, tint = colors.primary, modifier = Modifier.size(48.dp))
            Text(
                stringResource(
                    when (destination) {
                        DropDestination.Relay -> R.string.drop_hint_relay
                        is DropDestination.Collection -> R.string.drop_hint_collection
                    },
                ),
                style = MaterialTheme.typography.titleMedium,
                color = colors.primary,
                textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.drop_hint_more),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Shows each finished drop in [snackbarHostState], in order. */
@Composable
fun DropResultsEffect(snackbarHostState: SnackbarHostState) {
    val host = LocalDropHost.current ?: return
    val resources = LocalContext.current.resources
    LaunchedEffect(host, snackbarHostState) {
        host.receiver.events.collect { result ->
            snackbarHostState.showSnackbar(
                result.message(resources),
                duration = if (result is DropResult.Failed) SnackbarDuration.Long else SnackbarDuration.Short,
            )
        }
    }
}

@Preview(name = "拖入覆盖层", showBackground = true, widthDp = 320, heightDp = 360)
@Composable
private fun DropOverlayPreview() = WeChatBridgeTheme { DropOverlay(DropDestination.Relay) }
