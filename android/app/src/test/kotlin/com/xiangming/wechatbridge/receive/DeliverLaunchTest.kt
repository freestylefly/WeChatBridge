package com.xiangming.wechatbridge.receive

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.xiangming.wechatbridge.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
class DeliverLaunchTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val id = UUID.fromString("0B2E5C3A-1D4F-4E6A-9B7C-8D9E0F1A2B3C")

    @Test
    fun roundTripsThroughTheIntent() {
        val intent = DeliverLaunch.of(id, "chatgpt").intent(context)
        assertEquals(MainActivity::class.java.name, intent.component!!.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertEquals(DeliverLaunch(listOf(id.toString().uppercase()), "chatgpt"), DeliverLaunch.parse(intent))
    }

    @Test
    fun withoutTargetStillOpensThePanel() {
        val parsed = DeliverLaunch.parse(DeliverLaunch.of(id, null).intent(context))!!
        assertNull(parsed.targetId)
        val blank = DeliverLaunch.parse(
            DeliverLaunch.of(id, null).intent(context).putExtra(DeliverLaunch.EXTRA_TARGET_ID, "  "),
        )!!
        assertNull(blank.targetId)
    }

    @Test
    fun ignoresOtherIntents() {
        assertNull(DeliverLaunch.parse(null))
        assertNull(DeliverLaunch.parse(Intent(Intent.ACTION_MAIN)))
        // Our action but no batch.
        assertNull(DeliverLaunch.parse(Intent(DeliverLaunch.ACTION)))
        // A launcher intent carrying the extras is not a request.
        assertNull(
            DeliverLaunch.parse(
                Intent(Intent.ACTION_MAIN).putExtra(DeliverLaunch.EXTRA_BATCH_IDS, arrayOf(id.toString())),
            ),
        )
    }

    @Test
    fun onlyUuidsReachTheRoute() {
        val intent = Intent(DeliverLaunch.ACTION).putExtra(
            DeliverLaunch.EXTRA_BATCH_IDS,
            arrayOf("../settings", id.toString(), "a,b", id.toString()),
        )
        assertEquals(listOf(id.toString()), DeliverLaunch.parse(intent)!!.batchIds)
        val none = Intent(DeliverLaunch.ACTION).putExtra(DeliverLaunch.EXTRA_BATCH_IDS, arrayOf("x"))
        assertNull(DeliverLaunch.parse(none))
    }
}
