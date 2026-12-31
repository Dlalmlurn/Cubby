package cn.cubby.student.cancel

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.apis.HApi
import cn.cubby.generated.models.SendCancel
import cn.cubby.generated.models.SendOrder
import cn.cubby.student.sendorder.progress
import kotlinx.coroutines.launch

internal fun cancelReasonText(reason: Int?): String = when (reason) {
    0 -> "用户主动取消"
    1 -> "超时未到站"
    else -> "未知原因"
}

internal fun cancelGuidance(order: SendOrder): String = when (order.orderStatus.value) {
    1 -> "已支付未揽收：请联系工作人员线下处理"
    2 -> "订单已揽收，无法取消！"
    3 -> "订单已取消，原因：" + cancelReasonText(order.cancelReason?.value)
    4 -> "订单已拒收，无需取消！"
    else -> "待寄出且未支付时可取消订单，已到站也适用。"
}

internal fun applyCancel(order: SendOrder, result: SendCancel): SendOrder {
    val status = SendOrder.OrderStatus.entries.firstOrNull { it.value == result.orderStatus.value } ?: return order
    val reason = SendOrder.CancelReason.entries.firstOrNull { it.value == result.cancelReason.value }
        ?: order.cancelReason
    return order.copy(orderStatus = status, cancelReason = reason)
}

@Composable
internal fun CancelOrderSection(
    network: CubbyNetwork,
    order: SendOrder,
    logout: () -> Unit,
    enabled: Boolean,
    pay: (String) -> Unit,
    tracking: (String) -> Unit,
    onUpdated: (SendOrder) -> Unit,
) {
    var confirming by remember(order.orderId) { mutableStateOf(false) }
    var busy by remember(order.orderId) { mutableStateOf(false) }
    var message by remember(order.orderId) { mutableStateOf("") }
    var failed by remember(order.orderId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val api = remember(network) { network.retrofit.create(HApi::class.java) }

    fun submit() {
        if (busy) return
        confirming = false
        busy = true
        message = ""
        failed = false
        scope.launch {
            try {
                val result = network.request { api.sendOrdersOrderIdCancellationPost(order.orderId) }
                onUpdated(applyCancel(order, result))
                message = if (result.repeated) {
                    "订单已取消，原因：" + cancelReasonText(result.cancelReason.value)
                } else {
                    "订单已取消"
                }
            } catch (failure: ApiFailure) {
                if (!network.hasSession()) logout()
                else {
                    message = failure.message?.takeIf { it.isNotBlank() } ?: "取消失败，请重试！"
                    failed = true
                }
            } finally {
                busy = false
            }
        }
    }

    val status = order.orderStatus.value
    Caption(cancelGuidance(order), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    if (busy) Caption("正在取消订单…", Modifier.padding(horizontal = 20.dp))
    if (message.isNotEmpty()) Caption(message, Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        if (failed) Tone.Rose.text else DeepCoral)
    if (status == 0 || status == 2) Footer {
        if (status == 0) {
            Action("取消订单", Modifier.weight(1f), enabled && !busy, Paper) { confirming = true }
        }
        order.progress().paymentOrderId?.let { id ->
            Action("去支付", Modifier.weight(1f), enabled && !busy) { pay(id) }
        }
        if (status == 2) Action("查看物流", Modifier.weight(1f), enabled) { tracking(order.orderId) }
    }
    if (confirming && status == 0) {
        Dialog(onDismissRequest = { if (!busy) confirming = false }) {
            Panel(radius = 26.dp, padding = 22.dp) {
                Column(Modifier.fillMaxWidth().padding(vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(Modifier.size(54.dp).background(SoftCoral, CircleShape), contentAlignment = Alignment.Center) {
                        Glyph(Mark.Alert, DeepCoral, 28.dp)
                    }
                    Heading("确认取消订单？")
                    Caption(order.carrierName.value + " · " + order.sendCode)
                    Text("取消后寄件码将失效。若已交付物品，请联系柜台工作人员取回。", color = Secondary, fontSize = 14.sp,
                        textAlign = TextAlign.Center, lineHeight = 22.sp)
                    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Action("暂不取消", Modifier.weight(1f), !busy, Paper) { confirming = false }
                        Action("确认取消", Modifier.weight(1f), enabled && !busy) { submit() }
                    }
                }
            }
        }
    }
}
