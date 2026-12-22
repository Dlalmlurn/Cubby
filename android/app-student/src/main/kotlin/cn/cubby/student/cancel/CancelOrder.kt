package cn.cubby.student.cancel

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.generated.apis.HApi
import cn.cubby.generated.models.SendCancel
import cn.cubby.generated.models.SendOrder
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

    Text(cancelGuidance(order), style = MaterialTheme.typography.bodyMedium,
        color = if (order.orderStatus.value == 0) MaterialTheme.colorScheme.onSurfaceVariant
        else MaterialTheme.colorScheme.primary)
    if (order.orderStatus.value == 0) {
        OutlinedButton(enabled = !busy, onClick = { confirming = true }) { Text("取消订单") }
    }
    if (busy) Text("正在取消订单…", style = MaterialTheme.typography.bodySmall)
    if (message.isNotEmpty()) {
        Text(message, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyMedium)
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirming = false },
            title = { Text("确认取消订单") },
            text = { Text("取消后订单将置为已取消，未付款物品请及时退还。") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { submit() }) { Text("确认取消") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { confirming = false }) { Text("暂不取消") }
            },
        )
    }
}
