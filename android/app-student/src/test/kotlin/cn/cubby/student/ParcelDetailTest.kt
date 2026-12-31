package cn.cubby.student

import cn.cubby.generated.models.MyParcel
import cn.cubby.student.returns.RefusalAction
import cn.cubby.student.returns.parcelStatusSummary
import cn.cubby.student.returns.refusalAction
import org.junit.Assert.assertEquals
import org.junit.Test

class ParcelDetailTest {
    @Test
    fun `TC-I01-01 Bug #83 reopening uses the pending request from the current detail`() {
        val ready = MyParcel("P1", 0, currentLocation = "超期区")
        assertEquals(RefusalAction.Apply, ready.refusalAction())
        val reopened = ready.copy(pendingRefusalRequestId = 4_294_967_296L)
        assertEquals(RefusalAction.Withdraw(4_294_967_296L), reopened.refusalAction())
        assertEquals(RefusalAction.Apply, reopened.copy(pendingRefusalRequestId = null).refusalAction())
        assertEquals(RefusalAction.Withdraw(42L), reopened.copy(pendingRefusalRequestId = 42L).refusalAction())
        assertEquals(RefusalAction.StaffOnly, reopened.copy(currentLocation = null).refusalAction())
        for (status in listOf(2, 3)) {
            assertEquals(RefusalAction.Unavailable, reopened.copy(parcelStatus = status).refusalAction())
        }
    }

    @Test
    fun `TC-I01-03 TC-J03-01 Bug #88 only in-stock parcels show a location`() {
        assertEquals("状态：在库待取 · 当前位置：待上架", parcelStatusSummary(0, null))
        assertEquals("状态：在库待取 · 当前位置：01 号货架第 2 层", parcelStatusSummary(0, "01 号货架第 2 层"))
        assertEquals("状态：在库待取 · 当前位置：超期区", parcelStatusSummary(0, "超期区"))
        assertEquals("状态：已出库", parcelStatusSummary(2, null))
        assertEquals("状态：已退回", parcelStatusSummary(3, null))
        assertEquals("状态：—", parcelStatusSummary(null, null))
        assertEquals("状态：—", parcelStatusSummary(99, "超期区"))
    }
}
