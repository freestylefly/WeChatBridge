package com.xiangming.wechatbridge.core.deliver

import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * 「存入后一步投给上次目标」: port of iOS `QuickDeliver` (ios/Shared/QuickDeliver.swift).
 *
 * iOS posts a notification from the share extension and the tap opens the app
 * on delivery. Android receives and delivers in one process, so the rules stay
 * and the transport changes: `:app`'s `QuickDeliverNotification` posts, and a
 * tap opens `MainActivity` directly (no trampoline) with the target preselected.
 *
 * Pure rules only; wording is chosen by `:app` from [Body] (no strings here).
 */
object QuickDeliver {
    /** iOS `QuickDeliver.enabledKey`; on unless the user turned it off. */
    const val ENABLED_KEY = "com.xiangming.wechatbridge.ios.quickDeliver"

    /** iOS `QuickDeliver.category`. */
    const val CATEGORY = "relay.saved"
    const val BATCH_KEY = "batchID"
    const val TARGET_KEY = "targetID"

    /** An action's identifier is this plus a target id. */
    const val ACTION_PREFIX = "deliver."

    /** Notification buttons, and the card menu's quick entries. */
    const val MAX_TARGETS = 3

    /**
     * Android addition: a quick-deliver offer older than this is not posted,
     * and a posted notification times out after it. Replaces iOS's 90-second
     * one-shot hand-off (android-plan §1, 「一次性 intent、90 秒过期」).
     */
    val EXPIRY: Duration = Duration.ofHours(1)

    data class Target(val id: String, val name: String)

    /** iOS `isEnabled(_:)`: a missing value means on. */
    fun isEnabled(stored: Boolean?): Boolean = stored ?: true

    /**
     * iOS `store(_:in:)` + `targets(_:)`: the first [MAX_TARGETS] targets as the
     * app arranges them (`Preferences.Snapshot.targets()`, last used first).
     */
    fun targets(arranged: List<Target>): List<Target> = arranged.take(MAX_TARGETS)

    /** [name] resolves the display name (resource key or custom label) in `:app`. */
    @JvmName("targetsOfProfiles")
    fun targets(arranged: List<TargetProfile>, name: (TargetProfile) -> String): List<Target> =
        arranged.take(MAX_TARGETS).map { Target(it.id, name(it)) }

    /** iOS stores `[[id, name]]`; a malformed pair is skipped. */
    fun decodePairs(pairs: List<List<String>>): List<Target> =
        pairs.mapNotNull { if (it.size == 2) Target(it[0], it[1]) else null }.take(MAX_TARGETS)

    fun encodePairs(targets: List<Target>): List<List<String>> =
        targets.take(MAX_TARGETS).map { listOf(it.id, it.name) }

    /** What the body says; `:app` maps it to resources. */
    sealed interface Body {
        /** 「<head> · 点一下投递到「X」…」. */
        data class DeliverTo(val head: String, val targetName: String) : Body

        /** 「<head> · 点一下去投递」: no target, the tap opens the panel. */
        data class OpenPanel(val head: String) : Body
    }

    /** iOS `content(batchID:head:targets:)` without the platform type. */
    data class Content(
        val batchId: UUID,
        val body: Body,
        /** userInfo: [BATCH_KEY] → uppercase UUID, [TARGET_KEY] → first target id or "". */
        val userInfo: Map<String, String>,
        /** One per target, [ACTION_PREFIX] + id, in order. */
        val actions: List<Action>,
    ) {
        val targetId: String? get() = userInfo[TARGET_KEY]?.takeIf { it.isNotEmpty() }
    }

    data class Action(val identifier: String, val target: Target)

    fun content(batchId: UUID, head: String, targets: List<Target>): Content {
        val first = targets.firstOrNull()
        return Content(
            batchId = batchId,
            body = if (first != null) Body.DeliverTo(head, first.name) else Body.OpenPanel(head),
            userInfo = mapOf(BATCH_KEY to batchString(batchId), TARGET_KEY to (first?.id ?: "")),
            actions = actions(targets),
        )
    }

    /** iOS `makeCategory(targets:)`: one action per recent target. */
    fun actions(targets: List<Target>): List<Action> =
        targets.take(MAX_TARGETS).map { Action(ACTION_PREFIX + it.id, it) }

    data class Request(val batchId: UUID, val targetId: String?)

    /**
     * iOS `request(from:)`: what a tap asks for. An action names its target;
     * the body tap uses userInfo's target, and an empty one opens the panel.
     * Null when the batch id is missing or not a UUID.
     */
    fun request(userInfo: Map<String, String?>, actionIdentifier: String?): Request? {
        val raw = userInfo[BATCH_KEY] ?: return null
        val batchId = parseUuid(raw) ?: return null
        if (actionIdentifier != null && actionIdentifier.startsWith(ACTION_PREFIX)) {
            return Request(batchId, actionIdentifier.removePrefix(ACTION_PREFIX))
        }
        val target = userInfo[TARGET_KEY]
        return Request(batchId, target?.takeIf { it.isNotEmpty() })
    }

    /** Why no notification is posted; [Decision.Post] when one is. */
    sealed interface Decision {
        data class Post(val target: Target) : Decision
        enum class Skip : Decision { DISABLED, COLLECT_ENTRY, NO_TARGET, ALREADY_HANDLED, EXPIRED }
    }

    /**
     * Whether to offer quick delivery after a save (Android rules):
     * enabled, the plain 「微信流」 entry (a collected batch gets none: the next
     * batch follows at once, as on iOS), a last target, not posted or used for
     * this batch already, and saved within [EXPIRY].
     */
    fun decide(
        enabled: Boolean,
        collect: Boolean,
        lastTarget: Target?,
        batchId: UUID,
        savedAt: Instant,
        now: Instant,
        ledger: Ledger,
    ): Decision = when {
        !enabled -> Decision.Skip.DISABLED
        collect -> Decision.Skip.COLLECT_ENTRY
        lastTarget == null || lastTarget.id.isBlank() -> Decision.Skip.NO_TARGET
        !ledger.canPost(batchId) -> Decision.Skip.ALREADY_HANDLED
        isExpired(savedAt, now) -> Decision.Skip.EXPIRED
        else -> Decision.Post(lastTarget)
    }

    /** Fails closed: a save in the future (clock change) counts as expired too. */
    fun isExpired(savedAt: Instant, now: Instant): Boolean =
        savedAt.isAfter(now) || Duration.between(savedAt, now) >= EXPIRY

    /**
     * Once per batch: a batch gets at most one notification, and once its quick
     * launch was used (notification tap or the receipt's 「投给上次目标」) it is
     * neither posted again nor accepted again, so a re-delivered intent (recents,
     * recreated Activity) lands on the panel without a second hand-off.
     * Bounded to the most recent [capacity] batches; not thread-safe.
     */
    class Ledger(private val capacity: Int = DEFAULT_CAPACITY) {
        private val posted = LinkedHashSet<UUID>()
        private val consumed = LinkedHashSet<UUID>()

        init {
            require(capacity > 0) { "capacity must be positive" }
        }

        fun canPost(batchId: UUID): Boolean = batchId !in posted && batchId !in consumed

        /** True if this call claimed the post; false if it was posted or used before. */
        fun markPosted(batchId: UUID): Boolean {
            if (!canPost(batchId)) return false
            add(posted, batchId)
            return true
        }

        fun isConsumed(batchId: UUID): Boolean = batchId in consumed

        /** True the first time a batch's quick launch is used; false afterwards. */
        fun consume(batchId: UUID): Boolean {
            if (batchId in consumed) return false
            posted.remove(batchId)
            add(consumed, batchId)
            return true
        }

        /** The user dismissed the notification: it stays handled, nothing is re-posted. */
        fun dismiss(batchId: UUID) {
            consume(batchId)
        }

        private fun add(set: LinkedHashSet<UUID>, id: UUID) {
            set.remove(id)
            set.add(id)
            while (set.size > capacity) set.remove(set.first())
        }

        companion object {
            const val DEFAULT_CAPACITY = 64
        }
    }

    /** iOS writes `uuidString`, which is uppercase; DeliverLaunch does the same. */
    fun batchString(batchId: UUID): String = batchId.toString().uppercase()

    private fun parseUuid(raw: String): UUID? =
        runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { batchString(it).equals(raw, ignoreCase = true) }
}
