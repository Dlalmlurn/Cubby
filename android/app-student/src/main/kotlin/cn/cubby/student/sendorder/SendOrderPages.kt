package cn.cubby.student.sendorder

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.apis.GApi
import cn.cubby.generated.models.InboundCarrier
import cn.cubby.generated.models.SendAddress
import cn.cubby.generated.models.SendOrder
import cn.cubby.generated.models.SendQuote
import cn.cubby.generated.models.SendQuoteRequest
import cn.cubby.generated.models.SendRequest
import java.io.File
import kotlinx.coroutines.launch

private val ITEM_TYPES = listOf("文件", "衣物", "日用品", "数码", "食品", "其他")
private val CARRIERS = InboundCarrier.entries.map { it.value }

private fun statusName(order: SendOrder): String = when (order.orderStatus.value) {
    0 -> "待寄出"
    1 -> "已支付"
    2 -> "已揽收"
    3 -> "已取消"
    else -> "已拒收"
}

@Composable
internal fun SendHome(network: CubbyNetwork, logout: () -> Unit) {
    var orders by remember { mutableStateOf(emptyList<SendOrder>()) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        loading = true
        error = ""
        try {
            val api = network.retrofit.create(DApi::class.java)
            orders = network.request { api.sendOrdersGet(page = 1, pageSize = 20) }.items
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally {
            loading = false
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("寄件首页", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton({ refresh++ }, enabled = !loading) { Text("刷新") }
        TextButton(onClick = logout) { Text("退出") }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    if (loading) CircularProgressIndicator()
    if (!loading && error.isEmpty() && orders.isEmpty()) Text("暂无寄件订单", Modifier.padding(top = 48.dp))
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(orders, key = { it.orderId }) { order ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(order.carrierName.value + " · " + order.itemType.value + " · " + statusName(order))
                    Text("寄件码 " + order.sendCode, style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary)
                    Text("收件 " + order.receiverName + " " + order.receiverAddress)
                    Text("预计运费 " + (order.estimatedFee?.let { "¥ $it" } ?: "现场核价"),
                        style = MaterialTheme.typography.bodySmall)
                    if (order.orderStatus.value == 0) {
                        Text("到站截止 " + order.arrivalDeadline.take(16).replace('T', ' '),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun Picker(label: String, options: List<String>, selected: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("$label：${selected.ifEmpty { "请选择" }}") }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = {
                    expanded = false
                    onSelect(option)
                })
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun CreateOrder(network: CubbyNetwork, logout: () -> Unit) {
    val context = LocalContext.current
    val store = remember { DraftStore(File(context.filesDir, "send-drafts")) }
    var userId by remember { mutableStateOf<String?>(null) }
    var regions by remember { mutableStateOf(emptyList<String>()) }
    var carrier by remember { mutableStateOf(CARRIERS.first()) }
    var itemType by remember { mutableStateOf(ITEM_TYPES.first()) }
    var region by remember { mutableStateOf("") }
    var estimatedWeight by remember { mutableStateOf("") }
    var senderName by remember { mutableStateOf("") }
    var senderMobile by remember { mutableStateOf("") }
    var receiverName by remember { mutableStateOf("") }
    var receiverMobile by remember { mutableStateOf("") }
    var detailAddress by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(emptyList<SendAddress>()) }
    var quote by remember { mutableStateOf<SendQuote?>(null) }
    var created by remember { mutableStateOf<SendOrder?>(null) }
    var notice by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun run(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        notice = ""
        scope.launch {
            try {
                work()
            } catch (failure: ApiFailure) {
                if (!network.hasSession()) logout() else error = failure.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        try {
            userId = network.request { network.accounts.meGet() }.userId
            regions = network.request {
                network.retrofit.create(GApi::class.java).tariffRegionsGet()
            }.map { it.value }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        }
    }

    fun applyAddress(address: SendAddress) {
        receiverName = address.receiverName
        receiverMobile = address.receiverMobile
        val prefix = regions.firstOrNull { address.receiverAddress.startsWith(it) }
        if (prefix != null) {
            region = prefix
            detailAddress = address.receiverAddress.removePrefix(prefix)
        } else {
            detailAddress = address.receiverAddress
        }
        suggestions = emptyList()
        quote = null
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("寄件下单", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = logout) { Text("退出") }
        }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (notice.isNotEmpty()) Text(notice, color = MaterialTheme.colorScheme.primary)
        created?.let { order ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("寄件订单已提交", style = MaterialTheme.typography.titleMedium)
                    Text("寄件码：${order.sendCode}", style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary)
                    Text("订单号 ${order.orderId} · " + statusName(order))
                    Text("预计运费 " + (order.estimatedFee?.let { "$it 元" } ?: "暂无估价，请到站核价。"))
                    Text("到站截止 " + order.arrivalDeadline.take(16).replace('T', ' '))
                }
            }
        }
        Picker("快递公司", CARRIERS, carrier) { carrier = it; quote = null }
        Picker("物品类型", ITEM_TYPES, itemType) { itemType = it; quote = null }
        if (regions.isNotEmpty()) {
            Picker("收件地区", regions + "全部") { picked -> region = if (picked == "全部") "" else picked; quote = null }
        }
        Field("收件地区", region, { region = it; quote = null })
        Field("详细地址", detailAddress, { detailAddress = it; quote = null })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                run {
                    val api = network.retrofit.create(DApi::class.java)
                    val keyword = detailAddress.trim().ifEmpty { null }
                    suggestions = network.request { api.sendOrdersAddressesGet(keyword) }
                    if (suggestions.isEmpty()) error = "未找到匹配地址。"
                }
            }) { Text("联想地址") }
            OutlinedButton(enabled = !busy, onClick = {
                val current = created
                if (current != null) {
                    detailAddress = current.receiverAddress
                    suggestions = emptyList()
                }
            }) { Text("按订单补全地址") }
        }
        suggestions.forEach { address ->
            Card(Modifier.fillMaxWidth().clickable { applyAddress(address) }) {
                Column(Modifier.padding(12.dp)) {
                    Text(address.receiverName + " " + address.receiverMobile)
                    Text(address.receiverAddress, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Field("收件人姓名", receiverName, { receiverName = it })
        Field("收件人手机号", receiverMobile, { receiverMobile = it })
        Field("寄件人姓名", senderName, { senderName = it })
        Field("寄件人手机号", senderMobile, { senderMobile = it })
        Field("预计重量（千克，可空）", estimatedWeight, { estimatedWeight = it; quote = null })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                run {
                    val api = network.retrofit.create(DApi::class.java)
                    val result = network.request {
                        api.sendOrdersQuotePost(SendQuoteRequest(
                            carrierName = carrier, itemType = itemType,
                            region = region.trim().ifEmpty { null },
                            estimatedWeight = estimatedWeight.trim().ifEmpty { null },
                        ))
                    }
                    quote = result
                    notice = if (result.estimatedFee != null) {
                        "预计运费：${result.estimatedFee} 元，以现场核算为准"
                    } else {
                        "暂无估价，请到站核价。"
                    }
                }
            }) { Text("试算运费") }
            Button(enabled = !busy, onClick = {
                run {
                    val api = network.retrofit.create(DApi::class.java)
                    val order = network.request {
                        api.sendOrdersPost(SendRequest(
                            carrierName = carrier, itemType = itemType,
                            region = region.trim().ifEmpty { null },
                            estimatedWeight = estimatedWeight.trim().ifEmpty { null },
                            senderName = senderName.trim().ifEmpty { null },
                            senderMobile = senderMobile.trim().ifEmpty { null },
                            receiverName = receiverName.trim().ifEmpty { null },
                            receiverMobile = receiverMobile.trim().ifEmpty { null },
                            detailAddress = detailAddress.trim().ifEmpty { null },
                        ))
                    }
                    created = order
                    notice = "寄件订单已提交，寄件码：${order.sendCode}"
                }
            }) { Text("提交寄件") }
        }
        if (quote != null) {
            Text("当前试算：" + (quote?.estimatedFee?.let { "$it 元" } ?: "暂无估价，请到站核价。"),
                style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                val id = userId
                if (id != null) {
                    if (!store.save(id, SendDraft(
                            carrierName = carrier, itemType = itemType, region = region,
                            estimatedWeight = estimatedWeight, senderName = senderName, senderMobile = senderMobile,
                            receiverName = receiverName, receiverMobile = receiverMobile, detailAddress = detailAddress,
                        ))) {
                        error = "草稿操作失败，请重试！"
                    } else {
                        notice = "草稿已保存。"
                    }
                }
            }) { Text("保存草稿") }
            OutlinedButton(enabled = !busy, onClick = {
                val id = userId
                if (id != null) {
                    if (!store.hasDraft(id)) {
                        error = "暂无草稿。"
                    } else {
                        val draft = store.load(id)
                        if (draft == null) {
                            error = "草稿操作失败，请重试！"
                        } else {
                            carrier = draft.carrierName.ifBlank { CARRIERS.first() }
                            itemType = draft.itemType.ifBlank { ITEM_TYPES.first() }
                            region = draft.region
                            estimatedWeight = draft.estimatedWeight
                            senderName = draft.senderName
                            senderMobile = draft.senderMobile
                            receiverName = draft.receiverName
                            receiverMobile = draft.receiverMobile
                            detailAddress = draft.detailAddress
                            suggestions = emptyList()
                            quote = null
                            notice = "草稿已加载"
                        }
                    }
                }
            }) { Text("读取草稿") }
        }
    }
}

@Composable
internal fun OrderDetail(network: CubbyNetwork, logout: () -> Unit) {
    var orders by remember { mutableStateOf(emptyList<SendOrder>()) }
    var selected by remember { mutableStateOf<SendOrder?>(null) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(refresh) {
        loading = true
        error = ""
        try {
            val api = network.retrofit.create(DApi::class.java)
            orders = network.request { api.sendOrdersGet(page = 1, pageSize = 20) }.items
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally {
            loading = false
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("订单详情", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton({ refresh++ }, enabled = !loading) { Text("刷新") }
        TextButton(onClick = logout) { Text("退出") }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
    if (loading) CircularProgressIndicator()
    val detail = selected
    if (detail != null) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(detail.carrierName.value + " · " + detail.itemType.value + " · " + statusName(detail))
                Text("寄件码 " + detail.sendCode, style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary)
                Text("订单号 " + detail.orderId)
                Text("寄 " + detail.senderName + " " + detail.senderMobile)
                Text("收 " + detail.receiverName + " " + detail.receiverMobile)
                Text(detail.receiverAddress)
                Text("下单 " + detail.orderTime.take(19).replace('T', ' '))
                Text("到站截止 " + detail.arrivalDeadline.take(19).replace('T', ' '))
                Text("预计运费 " + (detail.estimatedFee?.let { "$it 元" } ?: "暂无估价，请到站核价。"))
                detail.actualFee?.let { Text("核定运费 $it 元 · 实重 ${detail.actualWeight.orEmpty()} 千克") }
                TextButton(onClick = { selected = null }) { Text("返回订单列表") }
            }
        }
    } else if (!loading && orders.isNotEmpty()) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(orders, key = { it.orderId }) { order ->
                Card(Modifier.fillMaxWidth().clickable {
                    scope.launch {
                        error = ""
                        try {
                            val api = network.retrofit.create(DApi::class.java)
                            selected = network.request { api.sendOrdersOrderIdGet(order.orderId) }
                        } catch (failure: ApiFailure) {
                            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
                        }
                    }
                }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(order.carrierName.value + " · " + statusName(order))
                        Text("寄件码 " + order.sendCode, color = MaterialTheme.colorScheme.primary)
                        Text("下单 " + order.orderTime.take(19).replace('T', ' '), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    } else if (!loading && error.isEmpty()) {
        Text("暂无寄件订单", Modifier.padding(top = 48.dp))
    }
}
