package com.xiangming.wechatbridge.core.collection

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.util.UUID

/**
 * One 「分批收集」 group: an ordered list of Ready batches the user is
 * gathering into a single delivery. Port of Swift `BatchCollection`; the JSON
 * property names are the Swift `Codable` keys; the JSON shape lives in
 * [BatchCollectionLedger] so `collections.json` moves between the Mac, iOS and
 * Android apps unchanged.
 */
data class BatchCollection(
    val id: UUID = UUID.randomUUID(),
    val createdAt: Instant = Instant.now(),
    val name: String = "",
    val batchIDs: List<UUID> = emptyList(),
    val status: Status = Status.COLLECTING,
    val targetName: String? = null,
    val detail: String? = null,
    val sceneName: String? = null,
    val defaultChatName: String? = null,
) {
    @Serializable
    enum class Status {
        /** Open: new collect-marked shares join this group. At most one at a time. */
        @SerialName("collecting") COLLECTING,

        /** Parked: kept, but later shares no longer enter it. */
        @SerialName("draft") DRAFT,

        /** Frozen while the app pastes it. */
        @SerialName("delivering") DELIVERING,

        @SerialName("delivered") DELIVERED,

        /** A delivery failed or was interrupted; the files are still held. */
        @SerialName("retry") RETRY,
    }
}
