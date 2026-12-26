package com.xiangming.wechatbridge.deliver

import android.annotation.SuppressLint
import android.content.Context
import com.xiangming.wechatbridge.core.deliver.DeliveryFormat
import com.xiangming.wechatbridge.core.deliver.TargetProfile

/**
 * The one call [DeliverViewModel] makes to hand a group over. Tests pass a
 * fake; production is [IntentDispatch]. [context] should be the Activity the
 * panel lives in (no `FLAG_ACTIVITY_NEW_TASK` then).
 */
fun interface Dispatch {
    fun dispatch(context: Context, request: DeliveryRequest, profile: TargetProfile): DispatchResult
}

/** Production [Dispatch]: the explicit Intent → package → chooser chain of [IntentDispatcher]. */
class IntentDispatch(private val dispatcher: IntentDispatcher) : Dispatch {
    override fun dispatch(context: Context, request: DeliveryRequest, profile: TargetProfile): DispatchResult =
        dispatcher.dispatch(context, request, profile)
}

/** Where a target stands on this device, as the grid shows it. */
enum class Installation {
    INSTALLED,

    /** A built-in or custom app that is not installed: the tile is greyed out and cannot send. */
    NOT_INSTALLED,

    /** The chooser or a SAF writer: nothing to install. */
    NOT_AN_APP,
    ;

    companion object {
        fun of(resolution: Resolution): Installation = when (resolution) {
            is Resolution.Installed -> INSTALLED
            is Resolution.NotInstalled -> NOT_INSTALLED
            Resolution.NotAnApp -> NOT_AN_APP
        }
    }
}

/**
 * The words the view model has to write into history (`state.json`
 * `targetName` and outcome detail). The panel's own wording stays in the UI.
 */
interface DeliverLabels {
    /** 「已交给 X」's X: the target's display name. */
    fun targetName(profile: TargetProfile): String

    /** Outcome detail kept with the batch, like iOS 「TXT + 图片 · 去向」. */
    fun deliveredDetail(format: DeliveryFormat, result: DispatchResult.Sent): String?

    /** iOS `finishCollectionDelivery` detail for a collection whose delivery did not go out. */
    fun collectionCancelled(): String = "cancelled"

    /** Same, for one that went out. */
    fun collectionDelivered(): String = "delivered"

    /** Ids and raw values only: for tests, and before strings exist. */
    object Plain : DeliverLabels {
        override fun targetName(profile: TargetProfile): String = profile.label ?: profile.id
        override fun deliveredDetail(format: DeliveryFormat, result: DispatchResult.Sent): String =
            listOfNotNull(format.rawValue, result.packageName ?: "chooser").joinToString(" · ")
    }
}

/**
 * Looks names up by resource name: `TargetProfile.displayNameKey`
 * (`target_chatgpt`…), `format_<rawValue>` and `deliver_collection_delivered` /
 * `deliver_collection_cancelled`, which the panel task (A3.5) adds to
 * `strings_deliver.xml`. Falls back to [DeliverLabels.Plain] for any missing one.
 */
class ResourceDeliverLabels(context: Context) : DeliverLabels {
    private val appContext = context.applicationContext

    @SuppressLint("DiscouragedApi")
    private fun string(name: String?): String? {
        if (name.isNullOrEmpty()) return null
        val id = appContext.resources.getIdentifier(name, "string", appContext.packageName)
        return if (id == 0) null else appContext.getString(id)
    }

    override fun targetName(profile: TargetProfile): String =
        profile.label ?: string(profile.displayNameKey) ?: DeliverLabels.Plain.targetName(profile)

    override fun deliveredDetail(format: DeliveryFormat, result: DispatchResult.Sent): String? {
        val formatName = string("format_${format.rawValue}") ?: format.rawValue
        val where = result.packageName?.let { pkg ->
            runCatching {
                val pm = appContext.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrDefault(pkg)
        } ?: string("deliver_via_chooser")
        return listOfNotNull(formatName, where).joinToString(" · ")
    }

    override fun collectionCancelled(): String = string("deliver_collection_cancelled") ?: super.collectionCancelled()

    override fun collectionDelivered(): String = string("deliver_collection_delivered") ?: super.collectionDelivered()
}
