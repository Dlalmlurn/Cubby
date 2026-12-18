package cn.cubby.student.sendorder

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DraftStoreTest {
    private fun tempDir(): File = Files.createTempDirectory("cubby-draft").toFile()

    @Test
    fun draftIsPerAccountAndMayMissFields() {
        val store = DraftStore(tempDir())
        val partial = SendDraft(receiverName = "丙", receiverMobile = "13900000003", detailAddress = "西湖区文三路 478 号")
        assertTrue(store.save("u1", partial))
        assertEquals(partial, store.load("u1"))
        assertNull(store.load("u2"))
        assertFalse(store.hasDraft("u2"))

        val updated = SendDraft(itemType = "文件", senderName = "甲")
        assertTrue(store.save("u1", updated))
        assertEquals(updated, store.load("u1"))
    }

    @Test
    fun failedSaveKeepsOldDraftAndInput() {
        val dir = tempDir()
        val normal = DraftStore(dir)
        val old = SendDraft(itemType = "文件", senderName = "甲")
        assertTrue(normal.save("u1", old))

        val failing = DraftStore(dir) { _, _ -> throw IOException("模拟本机写入失败") }
        val currentForm = SendDraft(itemType = "衣物", senderName = "甲")
        assertFalse(failing.save("u1", currentForm))
        assertEquals(currentForm.itemType, "衣物")
        assertEquals(old, normal.load("u1"))

        assertTrue(normal.save("u1", SendDraft(itemType = "衣物", senderName = "甲")))
        assertEquals("衣物", normal.load("u1")?.itemType)
    }
}
