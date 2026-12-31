package cn.cubby.student.sendhandle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.apis.EApi
import cn.cubby.generated.models.SendOrder
import cn.cubby.generated.models.SendPayment
import cn.cubby.generated.models.SendTracking
import cn.cubby.student.sendorder.progress
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

internal fun paymentOrders(orders: List<SendOrder>, orderId: String?): List<SendOrder> =
    if (orderId == null) orders.filter { it.progress().paymentOrderId != null }
    else orders.filter { it.orderId == orderId } // 单笔订单保留最新状态，即使已在别处支付。

internal fun SendOrder.withPayment(receipt: SendPayment): SendOrder {
    if (orderId != receipt.orderId) return this
    val status = when (receipt.orderStatus) {
        SendPayment.OrderStatus._1 -> SendOrder.OrderStatus._1
        SendPayment.OrderStatus._2 -> SendOrder.OrderStatus._2
    }
    return copy(orderStatus = status, payTime = receipt.payTime)
}

@Composable
internal fun Payment(
    network: CubbyNetwork,
    orderId: String? = null,
    onBack: (() -> Unit)? = null,
    logout: () -> Unit,
) {
    Orders(network, orderId, false, logout, onBack)
}

@Composable
internal fun Tracking(network: CubbyNetwork, orderId: String? = null, logout: () -> Unit) {
    Orders(network, orderId, true, logout)
}

@Composable
private fun Orders(
    network: CubbyNetwork,
    orderId: String?,
    tracking: Boolean,
    logout: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val api = remember(network) { network.retrofit.create(DApi::class.java) }
    val actions = remember(network) { network.retrofit.create(EApi::class.java) }
    var orders by remember(orderId, tracking) { mutableStateOf(emptyList<SendOrder>()) }
    var error by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var paying by remember { mutableStateOf(false) }

    fun failure(ex: ApiFailure) {
        if (!network.hasSession()) logout() else error = ex.message.orEmpty()
    }

    LaunchedEffect(orderId, tracking, refresh) {
        busy = true
        error = ""
        try {
            val loaded = if (orderId != null) {
                listOf(network.request { api.sendOrdersOrderIdGet(orderId) })
            } else {
                val all = mutableListOf<SendOrder>()
                var page = 1
                while (true) {
                    val result = network.request { api.sendOrdersGet(page = page, pageSize = 100) }
                    all.addAll(result.items)
                    if (all.size >= result.total || result.items.isEmpty()) break
                    page++
                }
                all.distinctBy { it.orderId }
            }
            orders = when {
                !tracking -> paymentOrders(loaded, orderId)
                orderId != null -> loaded
                else -> loaded.filter { it.orderStatus.value == 2 }
            }
        } catch (ex: ApiFailure) {
            failure(ex)
        } finally {
            busy = false
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            BackHandler { if (!paying) onBack() }
            TextButton(onClick = onBack, enabled = !paying) { Text("返回") }
        }
        Text(if (tracking) "物流详情" else "运费支付", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
        TextButton(onClick = { refresh++ }, enabled = !busy && !paying) { Text("刷新") }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    if (orders.isEmpty() && busy) CircularProgressIndicator()
    if (orders.isEmpty() && !busy && error.isEmpty()) {
        Text(if (tracking) "揽收后可查看物流。" else "暂无待支付订单", Modifier.padding(top = 40.dp))
    }
    val scope = rememberCoroutineScope()
    var hints by remember(orderId, tracking) { mutableStateOf(emptyMap<String, String>()) }
    var events by remember(orderId, tracking) { mutableStateOf(emptyMap<String, List<String>>()) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        items(orders, key = { it.orderId }) { order ->
            val id = order.orderId
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(order.carrierName.value + " · " + order.sendCode, style = MaterialTheme.typography.titleMedium)
                    if (tracking) {
                        if (order.orderStatus.value == 2) {
                            Collected(order)
                            Button(enabled = !busy, onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        val result = network.request { actions.sendOrdersOrderIdTrackingGet(id) }
                                        hints = hints + (id to when (result.trackingStatus) {
                                            SendTracking.TrackingStatus.OK -> if (result.events.isEmpty()) "暂无物流轨迹。" else ""
                                            SendTracking.TrackingStatus.EMPTY -> "暂无物流轨迹。"
                                            SendTracking.TrackingStatus.UNAVAILABLE -> "物流查询失败，请稍后重试！"
                                        })
                                        events = events + (id to result.events)
                                    } catch (ex: ApiFailure) {
                                        if (!network.hasSession()) logout()
                                        else hints = hints + (id to if (ex.code == "NETWORK") "物流查询失败，请稍后重试！" else ex.message.orEmpty())
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) { Text("查看物流") }
                            events[id]?.forEach { Text(it) }
                        } else Text("揽收后可查看物流。")
                    } else {
                        when (order.orderStatus.value) {
                            0 -> if (order.progress().paymentOrderId != null && order.actualWeight != null) {
                                Text("¥ " + order.actualFee, color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.headlineLarge)
                                Text("实重 " + order.actualWeight + " 千克")
                                Text("预计运费 " + (order.estimatedFee?.let { it + " 元" } ?: "现场核价"))
                                Button(enabled = !busy && !paying, modifier = Modifier.fillMaxWidth(), onClick = {
                                    paying = true
                                    scope.launch {
                                        try {
                                            val result = network.request { actions.sendOrdersOrderIdPaymentPost(id) }
                                            val state = result.orderStatus.value
                                            val name = if (state == 1) "已支付" else "已揽收"
                                            hints = hints + (id to if (result.repeated) "该订单已支付，当前状态为" + name + "。"
                                                else "支付成功，订单已置为已支付")
                                            orders = orders.map { it.withPayment(result) }
                                        } catch (ex: ApiFailure) {
                                            if (!network.hasSession()) logout() else hints = hints + (id to ex.message.orEmpty())
                                        } finally {
                                            paying = false
                                        }
                                    }
                                }) { Text("支付") }
                                Text("放弃办理请联系工作人员当场取消。", style = MaterialTheme.typography.bodySmall)
                            } else Text("请先完成到站核价！")
                            1 -> Text("已支付 · 待揽收")
                            2 -> Text("已揽收")
                            else -> Text("当前订单无法支付，请刷新详情！")
                        }
                    }
                    hints[id]?.takeIf { it.isNotBlank() }?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
}

@Composable
private fun Collected(order: SendOrder) {
    Text("已揽收 · " + order.waybillNo, color = MaterialTheme.colorScheme.primary)
    Text("寄  " + order.senderName + "  " + order.senderMobile)
    Text("收  " + order.receiverName + "  " + order.receiverMobile)
    Text(order.receiverAddress)
    HorizontalDivider()
    Text("实重 " + order.actualWeight + " 千克 · 实付 " + order.actualFee + " 元")
    listOf("下单" to order.orderTime, "到站" to order.arrivalTime, "支付" to order.payTime,
        "揽收" to order.collectTime).forEach { (name, value) ->
        value?.let {
            val time = OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
            Text(name + "    " + time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
        }
    }
}
