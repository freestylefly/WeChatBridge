package com.xiangming.wechatbridge.core

/**
 * Mirrors `WeChatReadError` on macOS / iOS. Every malformed, truncated or
 * suspicious export fails closed with [Kind.INVALID_TRANSCRIPT]; callers keep
 * the original file and show the localized message from `:app`.
 */
class WeChatReadException(
    val kind: Kind = Kind.INVALID_TRANSCRIPT,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message ?: kind.name, cause) {
    enum class Kind { INVALID_TRANSCRIPT, TRANSCRIPT_MISMATCH }

    companion object {
        /** Shorthand used by the parsers: `throw invalid("why")`. */
        fun invalid(reason: String? = null, cause: Throwable? = null) =
            WeChatReadException(Kind.INVALID_TRANSCRIPT, reason, cause)
    }
}
