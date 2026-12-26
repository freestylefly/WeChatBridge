package com.xiangming.wechatbridge.receive

import android.app.Activity
import android.view.DragEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Where a drop lands: the relay list (a new batch) or a collection's page (a new batch that joins it). */
sealed interface DropDestination {
    data object Relay : DropDestination

    data class Collection(val id: UUID) : DropDestination
}

/** The read grant a drop came with; released once its items are copied (or given up). */
fun interface DropGrant {
    fun release()
}

/** Asks for the dragged URIs' read grant. Replaceable so tests need no real drag. */
fun interface DropPermissions {
    /** Null when the system gave none (plain text needs none; a file then fails as unreadable). */
    fun request(event: DragEvent): DropGrant?
}

/**
 * `Activity.requestDragAndDropPermissions`: the grant lives at most as long
 * as [activity], so the copy has to finish while it is alive (as for
 * [ShareReceiverActivity]).
 */
class ActivityDropPermissions(private val activity: Activity) : DropPermissions {
    override fun request(event: DragEvent): DropGrant? =
        runCatching { activity.requestDragAndDropPermissions(event) }.getOrNull()?.let { permissions ->
            DropGrant { runCatching { permissions.release() } }
        }
}

/** What one drop came to; the screen turns it into a Snackbar. */
sealed interface DropResult {
    val destination: DropDestination

    data class Saved(
        override val destination: DropDestination,
        val receipt: ReceiptUiState.Saved,
        /** 「第 N 批」 once it joined the collection; null for a relay drop or when joining failed. */
        val collectedBatchNumber: Int? = null,
    ) : DropResult {
        /** Dropped on a collection's page but could not join it (the collection went away or is being delivered). */
        val notJoined: Boolean get() = destination is DropDestination.Collection && collectedBatchNumber == null
    }

    data class Failed(override val destination: DropDestination, val failure: ReceiveFailure) : DropResult
}

/**
 * Saves drops one after another, in the order they were dropped: a quick
 * second drop waits for the first instead of racing it, and each holds its own
 * grant until its copy is done (the grant lives as long as the Activity, so waiting is safe).
 *
 * [scope] is the Activity's: when it is destroyed the copy is cancelled,
 * [UriImporter] discards staging, and the grant is released after that.
 */
class DropReceiver(
    private val importer: UriImporter,
    private val scope: CoroutineScope,
    /** After a save: the relay list picks the batch up (`RelayStore.reload`). */
    private val reload: suspend () -> Unit = {},
    /**
     * Joins [batchId] to [collectionId] and returns 「第 N 批」, or null when
     * that collection cannot take it (`RelayStore.joinCollection`).
     */
    private val joinCollection: suspend (batchId: UUID, collectionId: UUID) -> Int? = { _, _ -> null },
    /** A batch joined the open collection: post or update 「收集中 · N 批」. */
    private val onCollected: () -> Unit = {},
) {
    private class Request(
        val items: List<ShareItem>,
        val grant: DropGrant?,
        val destination: DropDestination,
        val done: CompletableDeferred<Unit>,
    ) {
        val finished = AtomicBoolean(false)
    }

    /** Taken in drop order by one worker, so drops can never overtake or overwrite each other. */
    private val requests = Channel<Request>(Channel.UNLIMITED)
    private val results = Channel<DropResult>(Channel.UNLIMITED)
    private val _pending = MutableStateFlow(0)

    /** Drops accepted and not finished yet (queued or copying). */
    val pending: StateFlow<Int> = _pending.asStateFlow()

    val events: Flow<DropResult> = results.receiveAsFlow()

    private val worker: Job = scope.launch {
        try {
            for (request in requests) {
                try {
                    results.trySend(save(request.items, request.destination))
                } finally {
                    finish(request)
                }
            }
        } finally {
            // Cancelled (the Activity is gone): what is still queued is never copied; give its grants back.
            requests.close()
            while (true) finish(requests.tryReceive().getOrNull() ?: break)
        }
    }

    /**
     * Queues one drop. [items] were read from the clip inside the drop callback.
     * The returned job completes once the drop is saved, refused or given up.
     */
    fun drop(items: List<ShareItem>, grant: DropGrant?, destination: DropDestination): Job {
        _pending.update { it + 1 }
        val request = Request(items, grant, destination, CompletableDeferred())
        if (!worker.isActive || requests.trySend(request).isFailure) finish(request)
        return request.done
    }

    /** Only after the copy has finished, or was cancelled and its staging discarded. */
    private fun finish(request: Request) {
        if (!request.finished.compareAndSet(false, true)) return
        request.grant?.let { runCatching { it.release() } }
        _pending.update { it - 1 }
        request.done.complete(Unit)
    }

    private suspend fun save(items: List<ShareItem>, destination: DropDestination): DropResult {
        val outcome = try {
            importer.import(items, collect = false)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return DropResult.Failed(destination, ReceiveFailure.StorageFailed)
        }
        val receipt = when (val state = ReceiptUiState.from(outcome, collect = false)) {
            is ReceiptUiState.Saved -> state
            is ReceiptUiState.NotSaved -> return DropResult.Failed(destination, state.failure)
            is ReceiptUiState.Importing -> return DropResult.Failed(destination, ReceiveFailure.StorageFailed)
        }
        runCatching { reload() }.onFailure { if (it is CancellationException) throw it }
        val number = (destination as? DropDestination.Collection)?.let { target ->
            runCatching { joinCollection(receipt.batchId, target.id) }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()
        }
        if (number != null) runCatching(onCollected)
        return DropResult.Saved(destination, receipt, number)
    }
}
