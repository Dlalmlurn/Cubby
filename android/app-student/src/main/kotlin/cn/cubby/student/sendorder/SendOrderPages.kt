package cn.cubby.student.sendorder

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.apis.GApi
import cn.cubby.generated.models.Account
import cn.cubby.generated.models.InboundCarrier
import cn.cubby.generated.models.SendAddress
import cn.cubby.generated.models.SendOrder
import cn.cubby.generated.models.SendQuote
import cn.cubby.generated.models.SendQuoteRequest
import cn.cubby.generated.models.SendRequest
import cn.cubby.student.account.Barcode
import cn.cubby.student.account.maskMobile
import cn.cubby.student.cancel.CancelOrderSection
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class AddressLookup(val keyword: String?)
private class QuoteLookup(val inputs: SendQuoteRequest)

private val ITEM_TYPES = listOf("文件", "衣物", "日用品", "数码", "食品", "其他")
private val CARRIERS = InboundCarrier.entries.map { it.value }
private const val ORDER_PAGE_SIZE = 20

private suspend fun <T> draftIo(fallback: T, work: () -> T): T = try {
    withContext(Dispatchers.IO) { work() }
} catch (failure: Exception) {
    if (failure is kotlinx.coroutines.CancellationException) throw failure
    fallback
}

internal data class OrderProgress(
    val label: String,
    val hint: String? = null,
    val paymentOrderId: String? = null,
)

internal fun SendOrder.progress(): OrderProgress = when (orderStatus) {
    SendOrder.OrderStatus._0 -> when {
        arrivalTime == null -> OrderProgress("待寄出 · 到站截止 " + arrivalDeadline.take(16).replace('T', ' '))
        identityResult?.value == 0 -> OrderProgress("已到站 · 实名中止", hint = "请携带有效证件到柜台重新核验")
        actualFee != null -> OrderProgress("待支付", paymentOrderId = orderId)
        else -> OrderProgress("已到站 · 办理中")
    }
    SendOrder.OrderStatus._1 -> OrderProgress("已支付")
    SendOrder.OrderStatus._2 -> OrderProgress("已揽收")
    SendOrder.OrderStatus._3 -> OrderProgress("已取消")
    SendOrder.OrderStatus._4 -> OrderProgress("已拒收")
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
    OutlinedTextField(value, onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp))
}

// null 表示尚未填写，手动清空和草稿里的空字符串都应保留。
internal data class SenderFields(val name: String? = null, val mobile: String? = null) {
    fun withAccount(account: Account) = SenderFields(name ?: account.userName, mobile ?: account.mobile)
}

private val senderFieldsSaver = mapSaver<SenderFields>(
    save = { mapOf("name" to it.name, "mobile" to it.mobile) },
    restore = { SenderFields(it["name"] as String?, it["mobile"] as String?) },
)

@Composable
internal fun CreateOrder(
    network: CubbyNetwork, logout: () -> Unit, back: () -> Unit, created: (SendOrder) -> Unit,
) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var showAll by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val store = remember { DraftStore(File(context.filesDir, "send-drafts")) }
    var userId by remember { mutableStateOf<String?>(null) }
    var regions by remember { mutableStateOf(emptyList<String>()) }
    var carrier by rememberSaveable { mutableStateOf("") }
    var itemType by rememberSaveable { mutableStateOf("") }
    var region by rememberSaveable { mutableStateOf("") }
    var estimatedWeight by rememberSaveable { mutableStateOf("") }
    var sender by rememberSaveable(stateSaver = senderFieldsSaver) { mutableStateOf(SenderFields()) }
    val senderName = sender.name.orEmpty()
    val senderMobile = sender.mobile.orEmpty()
    var receiverName by rememberSaveable { mutableStateOf("") }
    var receiverMobile by rememberSaveable { mutableStateOf("") }
    var detailAddress by rememberSaveable { mutableStateOf("") }
    var suggestions by remember { mutableStateOf(emptyList<SendAddress>()) }
    var quote by remember { mutableStateOf<SendQuote?>(null) }
    var notice by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var addressLookup by remember { mutableStateOf<AddressLookup?>(null) }
    var quoteLookup by remember { mutableStateOf<QuoteLookup?>(null) }
    var noMatchingAddresses by remember { mutableStateOf(false) }
    val formActionsEnabled = !busy && addressLookup == null && quoteLookup == null

    fun run(work: suspend () -> Unit) {
        if (busy || addressLookup != null || quoteLookup != null) return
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

    val lookup = addressLookup
    LaunchedEffect(lookup) {
        if (lookup == null) return@LaunchedEffect
        try {
            val api = network.retrofit.create(DApi::class.java)
            val matches = network.request { api.sendOrdersAddressesGet(lookup.keyword) }
            if (addressLookup === lookup) {
                suggestions = matches
                noMatchingAddresses = matches.isEmpty()
            }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout()
            else if (addressLookup === lookup) error = failure.message.orEmpty()
        } finally {
            if (addressLookup === lookup) addressLookup = null
        }
    }

    val activeQuote = quoteLookup
    LaunchedEffect(activeQuote) {
        if (activeQuote == null) return@LaunchedEffect
        try {
            val api = network.retrofit.create(DApi::class.java)
            val result = network.request { api.sendOrdersQuotePost(activeQuote.inputs) }
            if (quoteLookup === activeQuote) {
                quote = result
                notice = result.estimatedFee?.let { "预计运费：$it 元，以现场核算为准" }
                    ?: "暂无估价，请到站核价。"
            }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout()
            else if (quoteLookup === activeQuote) error = failure.message.orEmpty()
        } finally {
            if (quoteLookup === activeQuote) quoteLookup = null
        }
    }

    fun invalidateQuote() {
        quoteLookup = null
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

    fun estimate() {
        invalidateQuote()
        error = ""
        notice = ""
        quoteLookup = QuoteLookup(SendQuoteRequest(
            carrierName = carrier.trim().ifEmpty { null },
            itemType = itemType.trim().ifEmpty { null },
            region = region.trim().ifEmpty { null },
            estimatedWeight = estimatedWeight.trim().ifEmpty { null },
        ))
    }

    LaunchedEffect(carrier, itemType, region, estimatedWeight, editing) {
        if (editing.isEmpty() && carrier.isNotBlank() && itemType.isNotBlank() && region.isNotBlank()) {
            kotlinx.coroutines.delay(350)
            if (quote == null && quoteLookup == null && addressLookup == null && !busy) estimate()
        }
    }
    BackHandler(editing.isNotEmpty()) { editing = "" }
    Column(Modifier.fillMaxSize()) {
        PageHeader("寄件下单", { if (editing.isEmpty()) back() else editing = "" }) {
            var drafts by remember { mutableStateOf(false) }
            RoundAction(Mark.Book, "寄件草稿") { drafts = true }
            DropdownMenu(drafts, { drafts = false }, containerColor = Color.White) {
                DropdownMenuItem(text = { Text("保存草稿") }, enabled = formActionsEnabled && userId != null, onClick = {
                    drafts = false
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
                })
                DropdownMenuItem(text = { Text("读取草稿") }, enabled = formActionsEnabled && userId != null, onClick = {
                    drafts = false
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
                                    noMatchingAddresses = false
                                    invalidateQuote()
                                    notice = "草稿已加载"
                                }
                            }
                        }
                    }
                })
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
            Panel {
                AddressRow(true, senderName, senderMobile, "") { editing = if (editing == "寄") "" else "寄" }
                if (editing == "寄") {
                    Field("寄件人姓名", senderName) { sender = sender.copy(name = it) }
                    Field("寄件人手机号", senderMobile) { sender = sender.copy(mobile = it) }
                    TextButton({ editing = "" }, Modifier.align(Alignment.End)) { Text("完成") }
                }
                HorizontalDivider(Modifier.padding(start = 42.dp))
                AddressRow(false, receiverName, receiverMobile, region + detailAddress) {
                    editing = if (editing == "收") "" else "收"
                }
                if (editing == "收") {
                    Field("收件人姓名", receiverName) { receiverName = it }
                    Field("收件人手机号", receiverMobile) { receiverMobile = it }
                    if (regions.isNotEmpty()) {
                        Picker("收件地区", regions, region) { picked -> region = picked; invalidateQuote() }
                    }
                    Field("收件地区", region, { region = it; invalidateQuote() })
                    Field("详细地址", detailAddress, {
                        detailAddress = it
                        addressLookup = null
                        suggestions = emptyList()
                        noMatchingAddresses = false
                        invalidateQuote()
                    })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = formActionsEnabled, onClick = {
                            error = ""
                            notice = ""
                            suggestions = emptyList()
                            noMatchingAddresses = false
                            addressLookup = AddressLookup(detailAddress.trim().ifEmpty { null })
                        }) { Text("联想地址") }
                        TextButton(enabled = formActionsEnabled && region.isNotEmpty(), onClick = {
                            region = ""
                            invalidateQuote()
                        }) { Text("清空地区") }
                    }
                    if (noMatchingAddresses) Text("未找到匹配地址。", color = MaterialTheme.colorScheme.error)
                    suggestions.forEach { address ->
                        Panel(onClick = { applyAddress(address); editing = "" }) {
                            Column(Modifier.padding(12.dp)) {
                                Text(address.receiverName + " " + address.receiverMobile)
                                Text(address.receiverAddress, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    TextButton({ editing = "" }, Modifier.align(Alignment.End)) { Text("完成") }
                }
            }
            Label("物品类型")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ITEM_TYPES.forEach { item ->
                    Choice(item, itemType == item, !busy, compact = true) {
                        itemType = if (itemType == item) "" else item
                        invalidateQuote()
                    }
                }
            }
            Panel(Modifier.padding(top = 14.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("预计重量", fontSize = 15.sp)
                    OutlinedTextField(estimatedWeight, { estimatedWeight = it; invalidateQuote() },
                        Modifier.weight(1f).padding(horizontal = 12.dp).heightIn(min = 46.dp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true, textStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.Bold, textAlign = TextAlign.End),
                        placeholder = { Caption("选填", Modifier.fillMaxWidth().wrapContentWidth(Alignment.End), Hint) },
                        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent,
                            focusedBorderColor = Color.Transparent))
                    Caption("kg")
                    TextButton({ focus.clearFocus(); estimate() }, enabled = formActionsEnabled) { Text("试算运费") }
                }
            }
            val companies = if (showAll || carrier in CARRIERS.drop(4)) CARRIERS else CARRIERS.take(4)
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Caption("快递公司", Modifier.weight(1f))
                if (carrier !in CARRIERS.drop(4)) {
                    TextButton({ showAll = !showAll }) { Text(if (showAll) "收起" else "全部 ${CARRIERS.size} 家") }
                } else Spacer(Modifier.height(48.dp))
            }
            Panel {
                companies.forEachIndexed { i, name ->
                    if (i > 0) HorizontalDivider(Modifier.padding(start = 78.dp))
                    val selected = carrier == name
                    Row(Modifier.fillMaxWidth().selectable(selected, enabled = !busy, role = Role.RadioButton) {
                        focus.clearFocus()
                        carrier = if (selected) "" else name
                        invalidateQuote()
                    }.padding(vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioMark(selected)
                        CarrierLogo(name, small = true)
                        Text(name, Modifier.weight(1f), fontSize = 15.sp)
                        if (selected) quote?.estimatedFee?.let { Text("¥$it", fontWeight = FontWeight.Bold) }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            if (userId == null) Caption("账户信息尚未加载，草稿暂不可用。")
        }
        if (error.isNotEmpty()) Caption(error, Modifier.padding(horizontal = 24.dp, vertical = 6.dp), Tone.Rose.text)
        if (notice.isNotEmpty()) Caption(notice, Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            if (quote == null) DeepCoral else Secondary)
        Footer {
            Column(Modifier.weight(1f)) {
                Caption("预估运费")
                Text(when {
                    quoteLookup != null -> "试算中…"
                    quote == null -> "¥ —"
                    else -> quote?.estimatedFee?.let { "¥$it" } ?: "现场核价"
                }, fontWeight = FontWeight.Bold, fontSize = 24.sp)
            }
            Action("提交订单", Modifier.weight(1.6f), formActionsEnabled) {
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
                    created(order)
                }
            }
        }
    }
}

@Composable
internal fun AddressRow(sender: Boolean, name: String, mobile: String, address: String, edit: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (edit != null) Modifier.clickable(onClick = edit) else Modifier)
        .padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(30.dp).background(if (sender) Ink else Coral, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            Text(if (sender) "寄" else "收", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
        Column(Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                Text(name.ifBlank { if (sender) "填写寄件人" else "填写收件人" }, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Caption(if (edit == null) mobile else mobile.maskMobile().ifEmpty { mobile })
            }
            if (!sender) Caption(address.ifBlank { "选择常用地址或手动填写" }, Modifier.padding(top = 4.dp))
        }
        if (edit != null) Glyph(Mark.Next, Hint, 16.dp)
    }
}

@Composable
internal fun SendHome(
    network: CubbyNetwork, logout: () -> Unit, create: () -> Unit,
    openOrder: (String) -> Unit, pay: (String) -> Unit, open: (String) -> Unit,
) {
    var orders by remember { mutableStateOf(emptyList<SendOrder>()) }
    var page by rememberSaveable { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    val lastPage = (total - 1).coerceAtLeast(0) / ORDER_PAGE_SIZE + 1
    var refresh by remember { mutableIntStateOf(0) }
    var error by remember(page, refresh) { mutableStateOf("") }
    var loading by remember(page, refresh) { mutableStateOf(true) }
    // 返回时保持页码，重新读取这一页的支付和取消状态。
    LaunchedEffect(page, refresh) {
        try {
            val api = network.retrofit.create(DApi::class.java)
            orders = emptyList()
            val result = network.request { api.sendOrdersGet(page = page, pageSize = ORDER_PAGE_SIZE) }
            total = result.total
            val availablePage = (result.total - 1).coerceAtLeast(0) / ORDER_PAGE_SIZE + 1
            if (page > availablePage) page = availablePage else orders = result.items
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally { loading = false }
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("寄件", Modifier.weight(1f), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                RoundAction(Mark.Refresh, "刷新", !loading) { refresh++ }
                var expanded by remember { mutableStateOf(false) }
                Box {
                    RoundAction(Mark.Book, "寄件查询") { expanded = true }
                    DropdownMenu(expanded, { expanded = false }, containerColor = Color.White) {
                        DropdownMenuItem({ Text("待支付订单") }, { expanded = false; open("payment") })
                        DropdownMenuItem({ Text("已揽收物流") }, { expanded = false; open("tracking") })
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Ink).drawBehind {
                drawCircle(Coral.copy(alpha = .14f), 100.dp.toPx(), Offset(60.dp.toPx(), size.height - 20.dp.toPx()))
            }.clickable(onClick = create).padding(22.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("寄快递", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                        listOf("中通", "圆通", "顺丰", "京东", "韵达").forEach { CarrierLogo(it, stacked = true) }
                    }
                }
                Box(Modifier.size(60.dp).background(Coral, CircleShape), contentAlignment = Alignment.Center) {
                    Glyph(Mark.Arrow, Color.White, 28.dp)
                }
            }
        }
        if (loading) item { CircularProgressIndicator() }
        if (error.isNotEmpty()) item { Caption(error, color = Tone.Rose.text) }
        if (lastPage > 1) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton({ page-- }, enabled = !loading && page > 1) { Text("上一页") }
                Caption("第 $page / $lastPage 页 · 共 $total 单")
                TextButton({ page++ }, enabled = !loading && page < lastPage) { Text("下一页") }
            }
        }
        if (!loading && orders.isEmpty() && error.isEmpty()) item { Caption("暂无寄件订单", Modifier.padding(top = 24.dp)) }
        val (active, history) = orders.partition { it.orderStatus.value <= 1 }
        listOf("进行中" to active, "历史订单" to history).forEach { (title, list) ->
            if (list.isNotEmpty()) {
                item { Heading(title, Modifier.padding(start = 2.dp, top = 12.dp, bottom = 2.dp)) }
                items(list, key = { it.orderId }) { order ->
                    OrderCard(order, { openOrder(order.orderId) }, pay)
                }
            }
        }
    }
}

@Composable
private fun OrderStatus(progress: OrderProgress) {
    val tone = when {
        progress.hint != null || progress.label == "已拒收" -> Tone.Rose
        progress.paymentOrderId != null -> Tone.Brand
        progress.label == "已支付" -> Tone.Sky
        progress.label == "已揽收" -> Tone.Leaf
        progress.label == "已取消" -> Tone.Mute
        else -> Tone.Sun
    }
    Pill(progress.label.substringBefore(" · 到站截止"), tone)
}

@Composable
private fun OrderCard(order: SendOrder, open: () -> Unit, pay: (String) -> Unit) {
    val progress = order.progress()
    Panel(onClick = open) {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OrderStatus(progress)
                Spacer(Modifier.weight(1f))
                val fee = order.actualFee ?: order.estimatedFee
                if (fee != null) Text("¥$fee", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                else Caption("未核价")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(order.senderName, Modifier.weight(1f, false), fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Glyph(Mark.Arrow, Hint, 18.dp)
                Text(order.receiverName, Modifier.weight(1f, false), fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val city = Regex("^(?:.+?(?:省|自治区))?(.+?市)").find(order.receiverAddress)?.groupValues?.get(1)
                Text(city ?: order.receiverAddress, Modifier.weight(2f), color = Secondary,
                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CarrierLogo(order.carrierName.value, small = true)
                Column(Modifier.weight(1f)) {
                    Caption(order.carrierName.value + " · " + order.itemType.value +
                        (order.actualWeight?.let { " · $it kg" } ?: ""))
                    Caption(if (order.orderStatus.value == 0 && order.arrivalTime == null)
                        "到站截止 " + order.arrivalDeadline.take(16).replace('T', ' ')
                    else "下单 " + order.orderTime.take(16).replace('T', ' '))
                }
                progress.paymentOrderId?.let { id ->
                    Action("去支付", small = true, color = Ink) { pay(id) }
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("订单号 " + order.orderId, Modifier.weight(1f), color = Secondary, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Caption(order.sendCode)
                Glyph(Mark.Next, Hint, 16.dp)
            }
        }
    }
}

@Composable
internal fun OrderDetail(
    network: CubbyNetwork, orderId: String, initialOrder: SendOrder?, logout: () -> Unit,
    back: () -> Unit, pay: (String) -> Unit, tracking: (String) -> Unit, newOrder: () -> Unit,
) {
    var detail by remember(orderId) { mutableStateOf(initialOrder?.takeIf { it.orderId == orderId }) }
    var refresh by remember { mutableIntStateOf(0) }
    var error by remember(orderId, refresh) { mutableStateOf("") }
    var loading by remember(orderId, refresh) { mutableStateOf(detail == null || refresh > 0) }
    LaunchedEffect(orderId, refresh) {
        if (!loading) return@LaunchedEffect
        try {
            val api = network.retrofit.create(DApi::class.java)
            detail = network.request { api.sendOrdersOrderIdGet(orderId) }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally { loading = false }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("订单详情", back) { RoundAction(Mark.Refresh, "刷新", !loading) { refresh++ } }
        if (error.isNotEmpty()) Caption(error, Modifier.padding(horizontal = 20.dp), Tone.Rose.text)
        if (loading) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
        detail?.let { order ->
            val progress = order.progress()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                progress.hint?.let {
                    Row(Modifier.fillMaxWidth().background(Tone.Rose.fill, RoundedCornerShape(16.dp)).padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Glyph(Mark.Alert, Tone.Rose.text)
                        Text(it, color = Tone.Rose.text, fontWeight = FontWeight.Bold)
                    }
                }
                Panel(radius = 24.dp, padding = 20.dp) {
                    Column(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        OrderStatus(progress)
                        Spacer(Modifier.height(12.dp))
                        Barcode(order.sendCode, 64)
                        Text(order.sendCode, Modifier.padding(vertical = 8.dp), fontWeight = FontWeight.Bold,
                            fontSize = 26.sp, letterSpacing = 3.sp, textAlign = TextAlign.Center)
                    }
                    HorizontalDivider()
                    Row(Modifier.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Caption("实际重量")
                            Text(order.actualWeight?.let { "$it kg" } ?: "待称重", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        }
                        VerticalDivider(Modifier.height(36.dp))
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Caption(if (order.actualFee != null) "核定运费" else "预估运费")
                            Text((order.actualFee ?: order.estimatedFee)?.let { "¥$it" } ?: "现场核价",
                                fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        }
                    }
                }
                Panel {
                    AddressRow(true, order.senderName, order.senderMobile, "")
                    HorizontalDivider(Modifier.padding(start = 42.dp))
                    AddressRow(false, order.receiverName, order.receiverMobile, order.receiverAddress)
                }
                Panel {
                    if (order.orderStatus.value == 0 && order.arrivalTime == null) {
                        DetailRow("到站截止", order.arrivalDeadline.take(16).replace('T', ' '), DeepCoral, divider = false)
                        HorizontalDivider()
                    }
                    DetailRow("快递公司", order.carrierName.value, divider = false)
                    DetailRow("物品类型", order.itemType.value)
                    DetailRow("下单时间", order.orderTime.take(19).replace('T', ' '))
                    DetailRow("订单号", order.orderId)
                    if (order.actualFee != null || order.estimatedFee == null) {
                        DetailRow("预计运费", order.estimatedFee?.let { "¥$it" } ?: "暂无估价，请到站核价。")
                    }
                }
                TextButton(newOrder, Modifier.align(Alignment.CenterHorizontally)) { Text("再寄一单") }
            }
            CancelOrderSection(network, order, logout, !loading, pay, tracking) { detail = it }
        }
    }
}
