package com.xiangming.wechatbridge.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CoreInfoTest {
    @Test
    fun manifestSchemaVersionMatchesOtherPlatforms() {
        assertEquals(1, CoreInfo.MANIFEST_SCHEMA_VERSION)
        assertEquals("core", CoreInfo.MODULE_NAME)
    }
}
