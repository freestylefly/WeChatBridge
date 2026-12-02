package com.xiangming.wechatbridge.core.deliver

/**
 * How much we know about one cell of the capability table. Only [VERIFIED]
 * means a real delivery was watched on a device; everything else is a guess
 * of decreasing quality and must be shown to the user as such.
 */
enum class Evidence {
    /** Delivered on an Android device and the outcome was observed. */
    VERIFIED,

    /**
     * Read from the target's intent filters (`query-activities`). Says the app
     * claims the MIME type, not that the model can read the content or that
     * `EXTRA_TEXT` survives.
     */
    DECLARED,

    /** Not installed on the test device and no result from any platform. */
    UNTESTED,

    /** Carried over from the iOS device tests; Android behaviour unconfirmed. */
    IOS_ONLY,
    ;

    /** Anything short of an Android device test is still owed to A3.7. */
    val needsDeviceTest: Boolean get() = this != VERIFIED
}
