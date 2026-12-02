package com.xiangming.wechatbridge.deliver

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Parcelable
import com.xiangming.wechatbridge.core.deliver.TargetKind
import com.xiangming.wechatbridge.core.deliver.TargetProfile
import java.io.File

/**
 * One file to hand over. [file] must already be a copy under
 * `<cacheDir>/deliveries/` (see [ShareFileProvider]); [displayName] is what
 * the receiver sees as `OpenableColumns.DISPLAY_NAME` (defaults to the file name).
 */
data class OutgoingFile(val file: File, val mimeType: String, val displayName: String? = null)

/**
 * Everything one Intent carries. This is the minimal input A3.4 maps a planned
 * delivery package to: one request per Intent (a group to send is one request).
 */
data class DeliveryRequest(
    val files: List<OutgoingFile>,
    /** The prompt or inline transcript, as `EXTRA_TEXT`; dropped (and reported) when over [IntentDispatcher.MAX_INLINE_TEXT_BYTES]. */
    val text: String? = null,
    val subject: String? = null,
    /** Title of the system chooser, if it comes to that. */
    val chooserTitle: CharSequence? = null,
)

/** Where a request goes. */
sealed interface Destination {
    /** A named app; [activity] is tried first, then the package alone, then the chooser. */
    data class App(val packageNames: List<String>, val activity: String? = null) : Destination

    /** The system chooser. */
    data object Chooser : Destination

    companion object {
        /** Null for the two SAF writers, which are not sent through an Intent. */
        fun of(profile: TargetProfile): Destination? = when {
            profile.isWriter -> null
            profile.kind == TargetKind.CHOOSER || profile.packageNames.isEmpty() -> Chooser
            else -> App(profile.packageNames, profile.sendActivity)
        }
    }
}

/** How far down the fallback chain a send went. */
enum class Route {
    /** `setClassName(package, activity)`. */
    EXPLICIT,

    /** `setPackage(package)`: the system picks the package's matching activity. */
    PACKAGE,

    /** `Intent.createChooser`; the user picks (the "pick X on the next screen" hint applies). */
    CHOOSER,
}

enum class RejectReason {
    /** No file and no text. */
    EMPTY,

    /** A file outside `<cacheDir>/deliveries/`: never shared. */
    OUTSIDE_DELIVERIES,

    /** A file that does not exist (cleaned up, or never written). */
    MISSING_FILE,

    /** Text only, and too large for a Binder transaction. Send it as a file. */
    TEXT_TOO_LARGE,
}

/** What [IntentDispatcher.dispatch] did. Never thrown: every case is a value. */
sealed interface DispatchResult {
    data class Sent(
        val route: Route,
        /** Null for [Route.CHOOSER] (the user picks). */
        val packageName: String?,
        /** Set for [Route.EXPLICIT] only. */
        val activity: String?,
        val uriCount: Int,
        /** False when the request had text and it was dropped for size. */
        val textAttached: Boolean,
    ) : DispatchResult {
        val viaChooser: Boolean get() = route == Route.CHOOSER
    }

    /** None of the target's packages is installed. Nothing was launched. */
    data class NotInstalled(val packageNames: List<String>) : DispatchResult

    /** The request itself is unusable. Nothing was launched. */
    data class Rejected(val reason: RejectReason) : DispatchResult

    /** Every step, the chooser included, failed to start. */
    data class LaunchFailed(val message: String?) : DispatchResult
}

/**
 * Builds and sends share Intents (android-plan §3.5).
 *
 * - One file: `ACTION_SEND` + `EXTRA_STREAM`, `type` = the file's MIME.
 * - Several: `ACTION_SEND_MULTIPLE` + `ArrayList<Uri>`, `type` = the common
 *   MIME ("image/" + wildcard for all images, the full wildcard when mixed).
 * - Always a `ClipData` holding every URI plus `FLAG_GRANT_READ_URI_PERMISSION`,
 *   or only the first URI of a multiple send is readable by the target.
 * - Text goes in `EXTRA_TEXT` (and the first ClipData item, as the framework
 *   would do itself) when under ~100 KB.
 * - Targeting: explicit activity → `setPackage` → chooser. A step is skipped
 *   when the package declares nothing that takes this action and MIME,
 *   because an explicit Intent would bypass the filter and hand the app
 *   something it never said it reads.
 */
class IntentDispatcher(private val resolver: TargetResolver) {

    /** The send Intent for [request], before any targeting. */
    sealed interface Built {
        data class Ready(val intent: Intent, val uris: List<Uri>, val textAttached: Boolean) : Built
        data class Invalid(val reason: RejectReason) : Built
    }

    fun build(context: Context, request: DeliveryRequest): Built {
        val text = request.text?.takeIf { it.isNotEmpty() }
        if (request.files.isEmpty() && text == null) return Built.Invalid(RejectReason.EMPTY)
        for (item in request.files) {
            if (!ShareFileProvider.isShareable(context, item.file)) return Built.Invalid(RejectReason.OUTSIDE_DELIVERIES)
            if (!item.file.isFile) return Built.Invalid(RejectReason.MISSING_FILE)
        }
        val fits = text != null && fitsInline(text)
        if (request.files.isEmpty() && !fits) return Built.Invalid(RejectReason.TEXT_TOO_LARGE)

        val streams = request.files.map {
            ShareFileProvider.uriFor(context, it.file, it.displayName ?: it.file.name) to normalizedMime(it.mimeType)
        }
        val intent = buildSendIntent(streams, text.takeIf { fits }, request.subject)
        return Built.Ready(intent, streams.map { it.first }, textAttached = fits)
    }

    /**
     * Sends [request] to [destination], starting from [context] (an Activity
     * where possible; otherwise `FLAG_ACTIVITY_NEW_TASK` is added).
     */
    fun dispatch(context: Context, request: DeliveryRequest, destination: Destination): DispatchResult {
        val built = when (val b = build(context, request)) {
            is Built.Invalid -> return DispatchResult.Rejected(b.reason)
            is Built.Ready -> b
        }
        val base = built.intent
        fun sent(route: Route, pkg: String?, activity: String?) =
            DispatchResult.Sent(route, pkg, activity, built.uris.size, built.textAttached)

        if (destination is Destination.App) {
            val resolution = resolver.resolve(destination.packageNames, destination.activity)
            if (resolution is Resolution.NotInstalled) return DispatchResult.NotInstalled(resolution.packageNames)
            if (resolution is Resolution.Installed) {
                val pkg = resolution.packageName
                val matching = resolver.matchingActivities(Intent(base).setPackage(pkg))
                val explicit = destination.activity?.takeIf { it in matching }
                if (explicit != null && launch(context, Intent(base).setClassName(pkg, explicit))) {
                    return sent(Route.EXPLICIT, pkg, explicit)
                }
                if (matching.isNotEmpty() && launch(context, Intent(base).setPackage(pkg))) {
                    return sent(Route.PACKAGE, pkg, null)
                }
            }
        }
        val chooser = Intent.createChooser(base, request.chooserTitle).apply {
            if (Build.VERSION.SDK_INT >= 24) {
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownReceivers(context))
            }
        }
        return try {
            context.startActivity(chooser.withTaskFlag(context))
            sent(Route.CHOOSER, null, null)
        } catch (e: RuntimeException) {
            DispatchResult.LaunchFailed(e.javaClass.simpleName)
        }
    }

    /** Sends to a built-in or custom profile. The two SAF writers are not Intent targets and come back as [DispatchResult.LaunchFailed]. */
    fun dispatch(context: Context, request: DeliveryRequest, profile: TargetProfile): DispatchResult {
        val destination = Destination.of(profile)
            ?: return DispatchResult.LaunchFailed("target ${profile.id} is written through SAF, not sent")
        return dispatch(context, request, destination)
    }

    private fun launch(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.withTaskFlag(context))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        // Not exported, or guarded by a permission we lack: try the next step.
        false
    }

    private fun Intent.withTaskFlag(context: Context): Intent =
        if (context is Activity) this else addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun ownReceivers(context: Context): Array<Parcelable> = arrayOf(
        ComponentName(context.packageName, "${context.packageName}.receive.SaveAlias"),
        ComponentName(context.packageName, "${context.packageName}.receive.CollectAlias"),
    )

    companion object {
        /** Ceiling for `EXTRA_TEXT`, well under the 1 MB Binder transaction limit (§3.5). */
        const val MAX_INLINE_TEXT_BYTES = 100 * 1024

        const val FALLBACK_MIME = "application/octet-stream"

        fun fitsInline(text: String): Boolean = text.toByteArray(Charsets.UTF_8).size <= MAX_INLINE_TEXT_BYTES

        fun normalizedMime(mime: String?): String {
            val m = mime?.trim()?.lowercase().orEmpty()
            val slash = m.indexOf('/')
            return if (slash <= 0 || slash == m.length - 1) FALLBACK_MIME else m
        }

        // Same MIME → it; same top-level type → "type/*"; otherwise "*/*".
        fun commonMime(mimes: List<String>): String {
            val normalized = mimes.map(::normalizedMime).distinct()
            if (normalized.isEmpty()) return "text/plain"
            if (normalized.size == 1) return normalized.first()
            val tops = normalized.map { it.substringBefore('/') }.distinct()
            return if (tops.size == 1) "${tops.first()}/*" else "*/*"
        }

        /** The untargeted send Intent for already-granted-able [streams] (URI to MIME). */
        fun buildSendIntent(streams: List<Pair<Uri, String>>, text: String?, subject: String? = null): Intent {
            val intent = when (streams.size) {
                0 -> Intent(Intent.ACTION_SEND).setType("text/plain")
                1 -> Intent(Intent.ACTION_SEND)
                    .setType(streams.first().second)
                    .putExtra(Intent.EXTRA_STREAM, streams.first().first)
                else -> Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType(commonMime(streams.map { it.second }))
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(streams.map { it.first }))
            }
            if (text != null) intent.putExtra(Intent.EXTRA_TEXT, text)
            if (subject != null) intent.putExtra(Intent.EXTRA_SUBJECT, subject)
            if (streams.isNotEmpty()) {
                val mimes = streams.map { it.second }.distinct().toTypedArray()
                val clip = ClipData(
                    ClipDescription(CLIP_LABEL, mimes),
                    ClipData.Item(text, null, streams.first().first),
                )
                streams.drop(1).forEach { clip.addItem(ClipData.Item(it.first)) }
                intent.clipData = clip
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return intent
        }

        private const val CLIP_LABEL = "WeChatBridge delivery"
    }
}
