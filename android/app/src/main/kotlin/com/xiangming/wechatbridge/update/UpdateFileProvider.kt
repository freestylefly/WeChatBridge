package com.xiangming.wechatbridge.update

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import com.xiangming.wechatbridge.R
import java.io.File

/** 仅向系统软件包安装器暴露 `<cacheDir>/updates/` 下已校验的更新 APK。 */
class UpdateFileProvider : FileProvider(R.xml.update_paths) {
    companion object {
        const val UPDATES_DIR = "updates"

        fun authority(context: Context): String = "${context.packageName}.update"

        fun updatesDir(context: Context): File =
            File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }

        fun uriFor(context: Context, apkFile: File): Uri {
            val root = updatesDir(context).canonicalFile
            val target = apkFile.canonicalFile
            require(target != root && target.path.startsWith(root.path + File.separator)) {
                "only APK files under cacheDir/$UPDATES_DIR/ may be installed"
            }
            return getUriForFile(context, authority(context), apkFile)
        }
    }
}
