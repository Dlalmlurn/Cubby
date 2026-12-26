package cn.cubby.student.sendorder

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.apis.GApi
import cn.cubby.generated.models.Account
import cn.cubby.generated.models.InboundCarrier
import cn.cubby.generated.models.SendAddress
import cn.cubby.generated.models.SendOrder
import cn.cubby.generated.models.SendQuote
import cn.cubby.generated.models.SendQuoteRequest
import cn.cubby.generated.models.SendRequest
import cn.cubby.student.cancel.CancelOrderSection
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ITEM_TYPES = listOf("文件", "衣物", "日用品", "数码", "食品", "其他")
private val CARRIERS = InboundCarrier.entries.map { it.value }

private suspend fun <T> draftIo(fallback: T, work: () -> T): T = try {
    withContext(Dispatchers.IO) { work() }
} catch (failure: Exception) {
    if (failure is kotlinx.coroutines.CancellationException) throw failure
    fallback
}

private fun submitState(order: SendOrder): String = when (order.orderStatus.value) {
    1 -> "已支付"
    2 -> "已揽收"
    3 -> "已取消"
    4 -> "已拒收"
    else -> when {
        order.actualFee != null -> "待支付"
        order.arrivalTime != null -> "已到站 · 办理中"
        else -> "待寄出 · 到站截止 " + order.arrivalDeadline.take(16).replace('T', ' ')
    }
}

// Code 128 条空宽度表，取自 account/Identity.kt 中私有实现（无法跨文件复用），这里保留寄件码展示所需的最小独立版本。
private val CODE128_WIDTHS =
    "212222 222122 222221 121223 121322 131222 122213 122312 132212 221213 221312 231212 112232 122132 122231 113222 123122 123221 223211 221132 221231 213212 223112 312131 311222 321122 321221 312212 322112 322211 212123 212321 232121 111323 131123 131321 112313 132113 132311 211313 231113 231311 112133 112331 132131 113123 113321 133121 313121 211331 231131 213113 213311 213131 311123 311321 331121 312113 312311 332111 314111 221411 431111 111224 111422 121124 121421 141122 141221 112214 112412 122114 122411 142112 142211 241211 221114 413111 241112 134111 111242 121142 121241 114212 124112 124211 411212 421112 421211 212141 214121 412121 111143 111341 131141 114113 114311 411113 411311 113141 114131 311141 411131 211412 211214 211232 2331112"
        .split(' ')

@Composable
private fun SendCodeBarcode(value: String) {
    if (!value.all { it.code in 32..126 }) {
        Text("寄件码 " + value, style = MaterialTheme.typography.bodyMedium)
        return
    }
    val symbols = remember(value) {
        val data = value.map { it.code - 32 }
        val check = (104 + data.mapIndexed { i, n -> (i + 1) * n }.sum()) % 103
        (listOf(104) + data + listOf(check, 106)).joinToString("") { CODE128_WIDTHS[it] }
    }
    Canvas(Modifier.fillMaxWidth().height(124.dp).background(Color.White).padding(vertical = 10.dp)) {
        val units = symbols.sumOf { it.digitToInt() } + 20
        val scale = size.width / units
        var x = 10
        symbols.forEachIndexed { i, c ->
            val end = x + c.digitToInt()
            if (i % 2 == 0) {
                val left = kotlin.math.round(x * scale)
                drawRect(Color.Black, Offset(left, 0f), Size(kotlin.math.round(end * scale) - left, size.height))
            }
            x = end
        }
    }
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
                    Text(order.carrierName.value + " · " + order.itemType.value + " · " + submitState(order))
                    Text("寄件码 " + order.sendCode, style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary)
                    Text("收件 " + order.receiverName + " " + order.receiverAddress)
                    Text("预计运费 " + (order.estimatedFee?.let { "¥ $it" } ?: "现场核价"),
                        style = MaterialTheme.typography.bodySmall)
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
            if (selected.isNotEmpty()) {
                DropdownMenuItem(text = { Text("清空") }, onClick = {
                    expanded = false
                    onSelect("")
                })
            }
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

// null 表示尚未填写，手动清空和草稿里的空字符串都应保留。
internal data class SenderFields(val name: String? = null, val mobile: String? = null) {
    fun withAccount(account: Account) = SenderFields(name ?: account.userName, mobile ?: account.mobile)
}

@Composable
internal fun CreateOrder(network: CubbyNetwork, logout: () -> Unit) {
    val context = LocalContext.current
    val store = remember { DraftStore(File(context.filesDir, "send-drafts")) }
    var userId by remember { mutableStateOf<String?>(null) }
    var regions by remember { mutableStateOf(emptyList<String>()) }
    var carrier by remember { mutableStateOf("") }
    var itemType by remember { mutableStateOf("") }
    var region by remember { mutableStateOf("") }
    var estimatedWeight by remember { mutableStateOf("") }
    var sender by remember { mutableStateOf(SenderFields()) }
    val senderName = sender.name.orEmpty()
    val senderMobile = sender.mobile.orEmpty()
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
            val account = network.request { network.accounts.meGet() }
            sender = sender.withAccount(account)
            userId = account.userId
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) {
                logout()
                return@LaunchedEffect
            }
            error = failure.message.orEmpty()
        }
        try {
            regions = network.request {
                network.retrofit.create(GApi::class.java).tariffRegionsGet()
            }.map { it.value }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        }
    }

    fun invalidateQuote() {
        quote = null
        if (notice.startsWith("预计运费：") || notice.startsWith("暂无估价")) notice = ""
    }

    fun applyAddress(address: SendAddress) {
        receiverName = address.receiverName
        receiverMobile = address.receiverMobile
        val prefix = regions.firstOrNull { address.receiverAddress.startsWith(it) }
        if (prefix != null) {
            region = prefix
            detailAddress = address.receiverAddress.removePrefix(prefix)
        } else {
            region = ""
            detailAddress = address.receiverAddress
        }
        suggestions = emptyList()
        invalidateQuote()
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
                    Text("订单号 ${order.orderId} · " + submitState(order))
                    Text("预计运费 " + (order.estimatedFee?.let { "$it 元" } ?: "暂无估价，请到站核价。"))
                }
            }
        }
        Picker("快递公司", CARRIERS, carrier) { carrier = it; invalidateQuote() }
        Picker("物品类型", ITEM_TYPES, itemType) { itemType = it; invalidateQuote() }
        if (regions.isNotEmpty()) {
            Picker("收件地区", regions, region) { picked -> region = picked; invalidateQuote() }
        }
        Field("收件地区", region, { region = it; invalidateQuote() })
        Field("详细地址", detailAddress, { detailAddress = it; invalidateQuote() })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                run {
                    val api = network.retrofit.create(DApi::class.java)
                    val keyword = detailAddress.trim().ifEmpty { null }
                    suggestions = network.request { api.sendOrdersAddressesGet(keyword) }
                    if (suggestions.isEmpty()) error = "未找到匹配地址。"
                }
            }) { Text("联想地址") }
            OutlinedButton(enabled = !busy && region.isNotEmpty(), onClick = {
                region = ""
                invalidateQuote()
            }) { Text("清空地区") }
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
        Field("寄件人姓名", senderName, { sender = sender.copy(name = it) })
        Field("寄件人手机号", senderMobile, { sender = sender.copy(mobile = it) })
        Field("预计重量（千克，可空）", estimatedWeight, { estimatedWeight = it; invalidateQuote() })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                run {
                    val api = network.retrofit.create(DApi::class.java)
                    val result = network.request {
                        api.sendOrdersQuotePost(SendQuoteRequest(
                            carrierName = carrier.trim().ifEmpty { null },
                            itemType = itemType.trim().ifEmpty { null },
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
                            carrierName = carrier.trim().ifEmpty { null },
                            itemType = itemType.trim().ifEmpty { null },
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
        if (userId == null) Text("账户信息尚未加载，草稿暂不可用。", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy && userId != null, onClick = {
                run {
                    val id = userId
                    if (id != null) {
                        val saved = draftIo(false) {
                            store.save(id, SendDraft(
                                carrierName = carrier, itemType = itemType, region = region,
                                estimatedWeight = estimatedWeight, senderName = senderName, senderMobile = senderMobile,
                                receiverName = receiverName, receiverMobile = receiverMobile, detailAddress = detailAddress,
                            ))
                        }
                        if (!saved) {
                            error = "草稿操作失败，请重试！"
                        } else {
                            notice = "草稿已保存。"
                        }
                    }
                }
            }) { Text("保存草稿") }
            OutlinedButton(enabled = !busy && userId != null, onClick = {
                run {
                    val id = userId
                    if (id != null) {
                        val present = draftIo<Boolean?>(null) { store.hasDraft(id) }
                        if (present == null) {
                            error = "草稿操作失败，请重试！"
                        } else if (!present) {
                            error = "暂无草稿。"
                        } else {
                            val draft = draftIo<SendDraft?>(null) { store.load(id) }
                            if (draft == null) {
                                error = "草稿操作失败，请重试！"
                            } else {
                                carrier = draft.carrierName
                                itemType = draft.itemType
                                region = draft.region
                                estimatedWeight = draft.estimatedWeight
                                sender = SenderFields(draft.senderName, draft.senderMobile)
                                receiverName = draft.receiverName
                                receiverMobile = draft.receiverMobile
                                detailAddress = draft.detailAddress
                                suggestions = emptyList()
                                invalidateQuote()
                                notice = "草稿已加载"
                            }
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
    var detailLoading by remember { mutableStateOf(false) }
    var latestRequest by remember { mutableIntStateOf(0) }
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
    if (loading || detailLoading) CircularProgressIndicator()
    val detail = selected
    if (detail != null) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(detail.carrierName.value + " · " + detail.itemType.value + " · " + submitState(detail))
                Text("寄件码 " + detail.sendCode, style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.primary)
                SendCodeBarcode(detail.sendCode)
                Text("订单号 " + detail.orderId)
                Text("寄 " + detail.senderName + " " + detail.senderMobile)
                Text("收 " + detail.receiverName + " " + detail.receiverMobile)
                Text(detail.receiverAddress)
                Text("下单 " + detail.orderTime.take(19).replace('T', ' '))
                Text("预计运费 " + (detail.estimatedFee?.let { "$it 元" } ?: "暂无估价，请到站核价。"))
                detail.actualFee?.let { Text("核定运费 $it 元 · 实重 ${detail.actualWeight.orEmpty()} 千克") }
                CancelOrderSection(network, detail, logout) { selected = it }
                TextButton(onClick = {
                    latestRequest += 1
                    detailLoading = false
                    error = ""
                    selected = null
                }) { Text("返回订单列表") }
            }
        }
    } else if (!loading && orders.isNotEmpty()) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(orders, key = { it.orderId }) { order ->
                Card(Modifier.fillMaxWidth().clickable {
                    latestRequest += 1
                    val token = latestRequest
                    error = ""
                    detailLoading = true
                    scope.launch {
                        try {
                            val api = network.retrofit.create(DApi::class.java)
                            val result = network.request { api.sendOrdersOrderIdGet(order.orderId) }
                            if (token == latestRequest) selected = result
                        } catch (failure: ApiFailure) {
                            if (token == latestRequest) {
                                if (!network.hasSession()) logout() else error = failure.message.orEmpty()
                            }
                        } finally {
                            if (token == latestRequest) detailLoading = false
                        }
                    }
                }) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(order.carrierName.value + " · " + submitState(order))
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
