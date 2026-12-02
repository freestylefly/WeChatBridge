package com.xiangming.wechatbridge.deliver

import android.annotation.SuppressLint
import android.content.Context
import com.xiangming.wechatbridge.core.deliver.TargetProfile

/** Display name outside Compose (notifications): custom label, else the string resource, else the id. */
@SuppressLint("DiscouragedApi")
fun TargetProfile.displayName(context: Context): String {
    label?.let { return it }
    val id = displayNameKey?.let { context.resources.getIdentifier(it, "string", context.packageName) } ?: 0
    return if (id != 0) context.getString(id) else this.id
}
