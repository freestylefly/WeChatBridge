package com.xiangming.wechatbridge.deliver

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.xiangming.wechatbridge.R
import java.io.File
import java.io.IOException

/**
 * The only provider other apps read from (android-plan §3.5).
 *
 * Authority `${applicationId}.share`; [R.xml.share_paths] maps nothing but
 * `<cacheDir>/deliveries/`. What leaves the app is always a copy made there,
 * never an original under `inbox/`. A subclass so it cannot collide with a
 * library's own `androidx.core.content.FileProvider` entry.
 */
class ShareFileProvider : FileProvider(R.xml.share_paths) {
    companion object {
        /** Must match `android:authorities` in AndroidManifest.xml. */
        fun authority(context: Context): String = "${context.packageName}$AUTHORITY_SUFFIX"

        const val AUTHORITY_SUFFIX = ".share"

        /** Directory name under `cacheDir`; must match share_paths.xml. */
        const val DELIVERIES = "deliveries"

        /** `<cacheDir>/deliveries/`, created on demand. */
        fun deliveriesDir(context: Context): File =
            File(context.cacheDir, DELIVERIES).apply { mkdirs() }

        /** Whether [file] lies inside [deliveriesDir] (after resolving `..` and links). */
        fun isShareable(context: Context, file: File): Boolean {
            val root = runCatching { deliveriesDir(context).canonicalFile }.getOrNull() ?: return false
            val target = runCatching { file.canonicalFile }.getOrNull() ?: return false
            return target != root && target.path.startsWith(root.path + File.separator)
        }

        /**
         * The `content://` URI for a delivery copy.
         * @throws IllegalArgumentException when [file] is outside [deliveriesDir].
         */
        fun uriFor(context: Context, file: File, displayName: String? = null): Uri {
            require(isShareable(context, file)) { "only files under cacheDir/$DELIVERIES/ may be shared" }
            return if (displayName != null) {
                getUriForFile(context, authority(context), file, displayName)
            } else {
                getUriForFile(context, authority(context), file)
            }
        }

        /** A fresh, empty `<cacheDir>/deliveries/<name>/` for one send. */
        @Throws(IOException::class)
        fun newDeliveryDir(context: Context, name: String): File {
            require(name.isNotBlank() && !name.contains('/') && name != "." && name != "..") { "bad directory name" }
            val dir = File(deliveriesDir(context), name)
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) throw IOException("cannot create delivery directory")
            return dir
        }
    }
}
