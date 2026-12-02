package com.xiangming.wechatbridge.saf

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.xiangming.wechatbridge.core.deliver.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TreeStoreTest {
    private lateinit var app: Application
    private val host = FakeTreeHost()
    private val vault = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AVault")
    private val folder = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocs")

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private fun store() = TreeStore(app.getSharedPreferences("trees-test", Context.MODE_PRIVATE), host)

    @Test
    fun notChosenUntilGrantedThenPersisted() {
        val store = store()
        assertEquals(TreeStatus.NOT_CHOSEN, store.status(TargetKind.VAULT))
        assertNull(store.writer(TargetKind.VAULT))
        assertEquals("微信流", store.root(TargetKind.VAULT).effectiveSubfolder)

        assertEquals(TreeStatus.GRANTED, store.grant(TargetKind.VAULT, vault))
        assertTrue(vault in host.persisted)
        assertNotNull(store.writer(TargetKind.VAULT))
        assertEquals(TreeStatus.NOT_CHOSEN, store.status(TargetKind.FOLDER))

        // A new process reads the same root back.
        val again = store()
        assertEquals(vault, again.root(TargetKind.VAULT).uri)
        assertEquals(TreeStatus.GRANTED, again.status(TargetKind.VAULT))
    }

    @Test
    fun revokedGrantOrVanishedRootIsLost() {
        val store = store()
        store.grant(TargetKind.FOLDER, folder)
        host.revoke(folder)
        assertEquals(TreeStatus.LOST, store.status(TargetKind.FOLDER))
        assertNull(store.writer(TargetKind.FOLDER))

        // Grant still listed but the provider no longer lets us in.
        store.grant(TargetKind.FOLDER, folder)
        host.tree(folder).granted = false
        assertEquals(TreeStatus.LOST, store.status(TargetKind.FOLDER))

        // Picking it again recovers.
        assertEquals(TreeStatus.GRANTED, store.grant(TargetKind.FOLDER, folder))
    }

    @Test
    fun replacingARootReleasesTheOldGrantUnlessStillUsed() {
        val store = store()
        store.grant(TargetKind.VAULT, vault)
        store.grant(TargetKind.FOLDER, vault)
        store.grant(TargetKind.FOLDER, folder)
        assertTrue(host.released.isEmpty()) // the vault still uses it
        store.grant(TargetKind.VAULT, folder)
        assertEquals(listOf(vault), host.released)
        store.clear(TargetKind.VAULT)
        assertEquals(listOf(vault), host.released) // folder still uses it
        assertEquals(TreeStatus.NOT_CHOSEN, store.status(TargetKind.VAULT))
    }

    @Test
    fun refusedGrantKeepsThePreviousRoot() {
        val store = store()
        store.grant(TargetKind.VAULT, vault)
        host.refuse = true
        assertEquals(TreeStatus.LOST, store.grant(TargetKind.VAULT, folder))
        assertEquals(vault, store.root(TargetKind.VAULT).uri)
        assertEquals(TreeStatus.GRANTED, store.status(TargetKind.VAULT))
    }

    @Test
    fun subfolderAndNameAndKindCheck() {
        val store = store()
        store.setSubfolder(TargetKind.VAULT, "收件箱/微信")
        assertEquals("收件箱/微信", store.root(TargetKind.VAULT).effectiveSubfolder)
        assertEquals("收件箱/微信", store().root(TargetKind.VAULT).subfolder)
        store.grant(TargetKind.VAULT, vault)
        assertEquals(host.tree(vault).nodes.getValue("root").name, store.folderName(TargetKind.VAULT))
        assertThrows(IllegalArgumentException::class.java) { store.status(TargetKind.APP) }
    }
}
