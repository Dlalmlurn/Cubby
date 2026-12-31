package cn.cubby.student.sendorder

import cn.cubby.generated.models.InboundCarrier
import cn.cubby.generated.models.SendOrder
import cn.cubby.generated.models.SendPayment
import cn.cubby.student.sendhandle.paymentOrders
import cn.cubby.student.sendhandle.withPayment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendOrderProgressTest {
    private val created = SendOrder(
        orderId = "A", sendCode = "SEND-A", orderStatus = SendOrder.OrderStatus._0,
        carrierName = InboundCarrier.中通快递, itemType = SendOrder.ItemType.文件,
        senderName = "甲", senderMobile = "13800000001", receiverName = "乙",
        receiverMobile = "13900000002", receiverAddress = "浙江省杭州市文三路",
        orderTime = "2026-06-01T18:00:00+08:00", arrivalLimitHours = 24,
        arrivalDeadline = "2026-06-02T18:00:00+08:00", estimatedFee = "8.00", tariffId = 1,
    )
    private val arrived = created.copy(arrivalTime = "2026-06-02T17:59:59+08:00")
    private val stopped = arrived.copy(identityResult = SendOrder.IdentityResult._0)
    private val verified = arrived.copy(identityResult = SendOrder.IdentityResult._1)
    private val rejected = verified.copy(
        inspectionResult = SendOrder.InspectionResult._0, orderStatus = SendOrder.OrderStatus._4,
    )
    private val priced = verified.copy(
        inspectionResult = SendOrder.InspectionResult._1, actualWeight = "2.350", actualFee = "12.00",
    )
    private val paid = priced.copy(orderStatus = SendOrder.OrderStatus._1, payTime = "2026-06-02T18:02:00+08:00")
    private val collected = paid.copy(orderStatus = SendOrder.OrderStatus._2)
    private val cancelled = priced.copy(orderStatus = SendOrder.OrderStatus._3)

    @Test
    fun `TC-E02-01 Bug #63 only an arrived and priced pending order offers payment`() {
        assertEquals("A", priced.progress().paymentOrderId)
        for (order in listOf(created, arrived, stopped, verified, paid, collected, cancelled, rejected)) {
            assertNull(order.progress().label, order.progress().paymentOrderId)
        }
    }

    @Test
    fun `TC-E02-01 Bug #63 payment opens the selected ID or all payable orders from the menu`() {
        val other = priced.copy(orderId = "B", sendCode = "SEND-B")
        val orders = listOf(other, arrived.copy(orderId = "C"), priced)
        val target = priced.progress().paymentOrderId
        assertEquals(listOf(priced), paymentOrders(orders, target))
        assertEquals(listOf(other, priced), paymentOrders(orders, null))
        assertTrue(paymentOrders(orders, "missing").isEmpty())
    }

    @Test
    fun `TC-E02-01 Bug #63 payment receipt removes only the matching payment action`() {
        val other = priced.copy(orderId = "B", sendCode = "SEND-B")
        val receipt = SendPayment("A", SendPayment.OrderStatus._1, "2026-06-02T18:02:00+08:00", repeated = false)
        val updated = listOf(other, priced).map { it.withPayment(receipt) }
        assertEquals(listOf(other, paid), updated)
        assertEquals(listOf(other), paymentOrders(updated, null))

        val repeated = receipt.copy(orderStatus = SendPayment.OrderStatus._2, repeated = true)
        assertEquals(collected, priced.withPayment(repeated))
    }

    @Test
    fun `TC-E02-01 Bug #63 a stale payment link shows the same order without another payment action`() {
        val refreshed = listOf(priced.copy(orderId = "B", sendCode = "SEND-B"), paid)
        val current = paymentOrders(refreshed, priced.progress().paymentOrderId).single()
        assertEquals(paid, current)
        assertNull(current.progress().paymentOrderId)
        assertEquals(listOf(refreshed.first()), paymentOrders(refreshed, null))
    }

    @Test
    fun `TC-E01-02 Bug #75 only a failed identity check prompts another counter visit`() {
        assertEquals(OrderProgress("待寄出 · 到站截止 2026-06-02 18:00"), created.progress())
        assertEquals(OrderProgress("已到站 · 办理中"), arrived.progress())
        assertEquals(OrderProgress("已到站 · 实名中止", hint = "请携带有效证件到柜台重新核验"), stopped.progress())
        assertEquals(OrderProgress("已到站 · 办理中"), verified.progress())
        assertEquals(OrderProgress("待支付", paymentOrderId = "A"), priced.progress())
    }

    @Test
    fun `TC-E01-02 Bug #75 payment collection cancellation and inspection rejection override progress`() {
        assertEquals(OrderProgress("已支付"), paid.progress())
        assertEquals(OrderProgress("已揽收"), collected.progress())
        assertEquals(OrderProgress("已取消"), cancelled.progress())
        assertEquals(OrderProgress("已取消"), stopped.copy(orderStatus = SendOrder.OrderStatus._3).progress())
        assertEquals(OrderProgress("已拒收"), rejected.progress())
    }
}
