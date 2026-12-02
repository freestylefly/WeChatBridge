package com.xiangming.wechatbridge.core.inbox

/**
 * Mirrors `InboxError`. `containerUnavailable` is gone with the App Group:
 * Android's inbox lives in the app's own `filesDir`. User-facing wording is
 * mapped from [kind] in `:app`; the message here is for logs only.
 */
sealed class InboxException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { UNSUPPORTED_ATTACHMENT, EMPTY_SHARE, MANIFEST_UNREADABLE }

    /** The shared item is not a file WeChatBridge can keep. [types] may be empty (unknown). */
    class UnsupportedAttachment(val types: List<String>) :
        InboxException(Kind.UNSUPPORTED_ATTACHMENT, "Unsupported attachment: ${types.joinToString()}")

    /** The share carried no files at all. */
    class EmptyShare : InboxException(Kind.EMPTY_SHARE, "The share contained no files")

    class ManifestUnreadable(val reason: String) :
        InboxException(Kind.MANIFEST_UNREADABLE, "Batch manifest unreadable: $reason")
}
