package cn.cubby.student.sendorder

import cn.cubby.generated.models.Account
import org.junit.Assert.assertEquals
import org.junit.Test

class SenderFieldsTest {
    private val account = Account(userName = "林晓", mobile = "13800000000")

    @Test
    fun `TC-D02-02 Bug #55 prefill verified mobile even without an account name`() {
        assertEquals(SenderFields("林晓", "13800000000"), SenderFields().withAccount(account))
        val unnamed = account.copy(userName = null)
        assertEquals(SenderFields(null, "13800000000"), SenderFields().withAccount(unnamed))
    }

    @Test
    fun `TC-D02-02 Bug #55 late profile preserves edits and explicit blanks`() {
        val edited = SenderFields(name = "李明")
        assertEquals(SenderFields("李明", "13800000000"), edited.withAccount(account))
        val cleared = SenderFields(name = "", mobile = "13900000000")
        assertEquals(cleared, cleared.withAccount(account))
        assertEquals(SenderFields("林晓", ""), SenderFields(mobile = "").withAccount(account))
    }
}
