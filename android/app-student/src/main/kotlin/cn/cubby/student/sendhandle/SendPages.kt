package cn.cubby.student.sendhandle

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.apis.EApi
import cn.cubby.generated.models.SendOrder
import cn.cubby.generated.models.SendPayment
import cn.cubby.generated.models.SendTracking
import cn.cubby.student.sendorder.AddressRow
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
    onBack: () -> Unit,
    logout: () -> Unit,
) {
    Orders(network, orderId, false, logout, onBack)
}

@Composable
internal fun Tracking(network: CubbyNetwork, orderId: String? = null, onBack: () -> Unit, logout: () -> Unit) {
    Orders(network, orderId, true, logout, onBack)
}

@Composable
private fun Orders(
    network: CubbyNetwork,
    orderId: String?,
    tracking: Boolean,
    logout: () -> Unit,
    onBack: () -> Unit,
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

    val scope = rememberCoroutineScope()
    var hints by remember(orderId, tracking) { mutableStateOf(emptyMap<String, String>()) }
    var events by remember(orderId, tracking) { mutableStateOf(emptyMap<String, List<String>>()) }
    fun query(id: String) {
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
            } finally { busy = false }
        }
    }

    fun pay(id: String) {
        if (busy || paying) return
        paying = true
        scope.launch {
            try {
                val result = network.request { actions.sendOrdersOrderIdPaymentPost(id) }
                val name = if (result.orderStatus.value == 1) "已支付" else "已揽收"
                hints = hints + (id to if (result.repeated) "该订单已支付，当前状态为" + name + "。"
                    else "支付成功，订单已置为已支付")
                orders = orders.map { it.withPayment(result) }
            } catch (ex: ApiFailure) {
                if (!network.hasSession()) logout() else hints = hints + (id to ex.message.orEmpty())
            } finally { paying = false }
        }
    }

    BackHandler { if (!paying) onBack() }
    Column(Modifier.fillMaxSize()) {
        PageHeader(if (tracking) "物流详情" else "运费支付", { if (!paying) onBack() }) {
            RoundAction(Mark.Refresh, "刷新", !busy && !paying) { refresh++ }
        }
        if (error.isNotEmpty()) Caption(error, Modifier.padding(horizontal = 20.dp), Tone.Rose.text)
        if (orders.isEmpty() && busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
        if (orders.isEmpty() && !busy && error.isEmpty()) {
            Caption(if (tracking) "揽收后可查看物流。" else "暂无待支付订单", Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            items(orders, key = { it.orderId }) { order ->
                val id = order.orderId
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (tracking) {
                        if (order.orderStatus.value == 2) {
                            if (orderId != null) LaunchedEffect(id) { query(id) }
                            Collected(order, events[id].orEmpty())
                            Action(if (events.containsKey(id)) "刷新物流" else "查看物流", Modifier.fillMaxWidth(), !busy) { query(id) }
                        } else Caption("揽收后可查看物流。")
                    } else if (order.canPay()) {
                        Price(order)
                        if (orderId == null) {
                            Action("支付 ¥${order.actualFee}", Modifier.fillMaxWidth(), !busy && !paying) { pay(id) }
                        }
                    } else {
                        Panel {
                            DetailRow(order.carrierName.value, order.sendCode, divider = false)
                            DetailRow("支付状态", when (order.orderStatus.value) {
                                0 -> "请先完成到站核价！"
                                1 -> "已支付 · 待揽收"
                                2 -> "已揽收"
                                else -> "当前订单无法支付，请刷新详情！"
                            }, DeepCoral)
                        }
                    }
                    hints[id]?.takeIf { it.isNotBlank() }?.let { Caption(it, color = DeepCoral) }
                }
            }
        }
        val single = orders.singleOrNull()
        if (!tracking && orderId != null && single != null && single.canPay()) Footer {
            Action(if (paying) "支付中…" else "支付 ¥${single.actualFee}", Modifier.fillMaxWidth(),
                !busy && !paying) { pay(single.orderId) }
        }
    }
}

private fun SendOrder.canPay() = progress().paymentOrderId != null && actualWeight != null

@Composable
private fun Price(order: SendOrder) {
    Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Pill("待支付")
        Row {
            Text("¥ ", Modifier.alignByBaseline(), fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text(order.actualFee.orEmpty(), Modifier.alignByBaseline(), fontSize = 54.sp, fontWeight = FontWeight.Bold)
        }
        Caption("预计运费 " + (order.estimatedFee?.let { "¥$it" } ?: "现场核价"))
    }
    Panel {
        DetailRow(order.carrierName.value, order.sendCode, divider = false)
        DetailRow("实际重量", "${order.actualWeight} kg")
        DetailRow("核定运费", "¥${order.actualFee}")
        if (order.identityResult?.value == 1) DetailRow("实名核验", "通过", Tone.Leaf.text)
        if (order.inspectionResult?.value == 1) DetailRow("物品验视", "通过", Tone.Leaf.text)
    }
    Label("支付方式 · 模拟支付")
    var method by remember(order.orderId) { mutableIntStateOf(0) }
    Panel {
        listOf("微信支付", "支付宝").forEachIndexed { index, label ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 44.dp))
            Row(Modifier.fillMaxWidth().selectable(method == index, role = Role.RadioButton) { method = index }
                .padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(if (index == 0) Tone.Leaf.text else Tone.Sky.text, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center) { Glyph(if (index == 0) Mark.Chat else Mark.Wallet, Color.White) }
                Text(label, Modifier.weight(1f), fontSize = 15.sp)
                RadioMark(method == index)
            }
        }
    }
    Caption("放弃办理请联系工作人员当场取消。")
}

@Composable
private fun Collected(order: SendOrder, events: List<String>) {
    Panel {
        Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CarrierLogo(order.carrierName.value, small = true)
            Text(order.carrierName.value, Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Pill("已揽收", Tone.Leaf)
        }
        Text(order.waybillNo.orEmpty(), Modifier.padding(vertical = 14.dp), fontSize = 24.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        HorizontalDivider()
        AddressRow(true, order.senderName, order.senderMobile, "")
        HorizontalDivider()
        AddressRow(false, order.receiverName, order.receiverMobile, order.receiverAddress)
    }
    Panel {
        val steps = events.map { it to "" } + listOf("已揽收" to order.collectTime, "已支付 ¥${order.actualFee}" to order.payTime,
            "到站验视 · ${order.actualWeight} kg" to order.arrivalTime, "已下单" to order.orderTime).mapNotNull { (label, value) ->
            value?.let {
                val time = OffsetDateTime.parse(it).atZoneSameInstant(ZoneId.of("Asia/Shanghai"))
                label to time.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
            }
        }
        Column(Modifier.padding(top = 20.dp)) {
            steps.forEachIndexed { index, (label, time) ->
                Column(Modifier.fillMaxWidth().drawBehind {
                    val center = Offset(10.dp.toPx(), 11.dp.toPx())
                    if (index < steps.lastIndex) drawLine(Line, center, center.copy(y = size.height + center.y), 1.5.dp.toPx())
                    if (index == 0) drawCircle(SoftCoral, 9.dp.toPx(), center)
                    drawCircle(if (index == 0) Coral else Color(0xFFDCD5CD), 5.dp.toPx(), center)
                }.padding(start = 32.dp, bottom = 20.dp)) {
                    Text(label, fontSize = 15.sp, color = if (index == 0) DeepCoral else Secondary,
                        fontWeight = if (index == 0) FontWeight.Bold else FontWeight.Normal)
                    if (time.isNotEmpty()) Caption(time, Modifier.padding(top = 3.dp), Hint)
                }
            }
        }
    }
}
