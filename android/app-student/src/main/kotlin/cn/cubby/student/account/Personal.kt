package cn.cubby.student.account

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.*
import cn.cubby.core.ui.*
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.models.*
import kotlinx.coroutines.launch
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

// 公共客户端对发码入口默认匿名，换绑须显式携带原登录会话。
internal interface RebindApi {
    @POST("verification-codes")
    suspend fun send(@Header("Authorization") auth: String,
                     @Body input: VerificationCodesPostRequest): Response<VerificationCodesPost200Response>
}

// Retrofit 默认会把生成枚举的 _0、_1 直接写进查询串，契约要求这里传数字。
internal interface OrderCounts {
    @GET("send-orders?page=1&pageSize=1")
    suspend fun count(@Query("status") status: Int): Response<SendPage>
}

@Composable
internal fun Profile(net: CubbyNetwork, logout: () -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf<Account?>(null) }
    var ready by remember { mutableStateOf<Int?>(null) }
    var feedbacks by remember { mutableStateOf<Int?>(null) }
    var active by remember { mutableStateOf<Int?>(null) }
    var number by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var section by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf(emptyList<String>()) }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    fun failure(e: ApiFailure) {
        if (!net.hasSession()) logout() else message = e.message.orEmpty()
    }
    LaunchedEffect(Unit) {
        try {
            account = net.request { net.accounts.meGet() }
            val pending = net.request { net.accounts.meParcelsGet(1, 1, "READY") }.total
            val count = net.request { net.accounts.meFeedbacksGet(1, 1) }.total
            ready = pending
            feedbacks = count
            val orders = net.retrofit.create(OrderCounts::class.java)
            active = net.request { orders.count(0) }.total + net.request { orders.count(1) }.total
        } catch (e: ApiFailure) { if (account == null || !net.hasSession()) failure(e) }
    }
    LaunchedEffect(section, page) {
        rows = emptyList()
        total = 0
        try {
            when (section) {
                "我的反馈" -> {
                    val data = net.request { net.accounts.meFeedbacksGet(page, 10) }
                    total = data.total
                    rows = data.items.map {
                        val state = when (it.pending.value) {
                            "REVIEW" -> "待复核"
                            "CLASSIFY" -> "待分类"
                            else -> listOf("待调查","处理中","已找回","已结案").getOrNull(it.exceptionStatus ?: -1).orEmpty()
                        }
                        "$state · ${it.parcelId}\n${it.text}\n" + it.publicConclusion.orEmpty()
                    }
                }
                "常用地址" -> {
                    val api = net.retrofit.create(DApi::class.java)
                    rows = net.request { api.sendOrdersAddressesGet() }.map {
                        it.receiverName + "　" + it.receiverMobile + "\n" + it.receiverAddress
                    }
                }
            }
        } catch (e: ApiFailure) { failure(e) }
    }
    fun rebind(send: Boolean) {
        busy = true
        scope.launch {
            try {
                if (send) {
                    val token = context.getSharedPreferences("cubby_session", Context.MODE_PRIVATE)
                        .getString("token", null) ?: return@launch logout()
                    val api = net.retrofit.create(RebindApi::class.java)
                    net.request { api.send("Bearer $token", VerificationCodesPostRequest(number,"REBIND")) }
                    message = "验证码已发送"
                } else {
                    account = net.request { net.accounts.meMobilePut(SessionsPostRequest(number,code)) }.account
                    number = ""
                    code = ""
                    message = "手机号已换绑"
                }
            } catch (e: ApiFailure) {
                if (e.code == "ORIGINAL_LOGIN_REQUIRED" || e.code == "UNAUTHORIZED") logout() else failure(e)
            } finally { busy = false }
        }
    }
    fun select(target: String) {
        page = 1
        message = ""
        section = target
    }
    if (section.isNotEmpty()) {
        androidx.activity.compose.BackHandler { select("") }
        Column(Modifier.fillMaxSize()) {
            PageHeader(section, { select("") })
            LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (message.isNotBlank()) item { Caption(message, color = DeepCoral) }
                if (section == "修改手机号") {
                    item {
                        Panel {
                            Spacer(Modifier.height(14.dp))
                            OutlinedTextField(number, { number = it }, Modifier.fillMaxWidth(),
                                label = { Text("新手机号") }, singleLine = true, shape = RoundedCornerShape(14.dp))
                            OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(),
                                label = { Text("短信验证码") }, singleLine = true, shape = RoundedCornerShape(14.dp),
                                trailingIcon = { TextButton({ rebind(true) }, enabled = !busy) { Text("发送验证码") } })
                            Action("换绑手机号", Modifier.fillMaxWidth().padding(vertical = 16.dp), !busy) { rebind(false) }
                        }
                    }
                } else {
                    if (rows.isEmpty()) item { Caption("暂无记录") }
                    items(rows) { Panel { Text(it, Modifier.padding(vertical = 16.dp), fontSize = 15.sp) } }
                    if (total > 10) item { Pager(page, total) { page = it } }
                }
            }
        }
        return
    }
    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            val name = account?.userName.orEmpty()
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Avatar(name, large = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(name.ifBlank { "同学" }, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Text(account?.mobile.orEmpty().maskMobile(), fontSize = 14.sp, color = Secondary)
                }
                RoundAction(Mark.Code, "取件身份码") { open("identity") }
            }
        }
        if (message.isNotEmpty()) item { Caption(message, color = DeepCoral) }
        item {
            Panel(padding = 0.dp) {
                Row(Modifier.padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf("待取" to ready, "寄件中" to active, "反馈" to feedbacks).forEachIndexed { i, (title, count) ->
                        if (i > 0) VerticalDivider(Modifier.height(36.dp))
                        Column(Modifier.weight(1f).clickable {
                            when (i) {
                                0 -> open("pending")
                                1 -> open("send")
                                else -> select("我的反馈")
                            }
                        }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(count?.toString() ?: "–", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Caption(title, Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
        item {
            Panel {
                MenuRow(Mark.Code, "取件身份码") { open("identity") }
                MenuRow(Mark.History, "取件记录", true) { open("history") }
                MenuRow(Mark.Box, "全部包裹", true) { open("parcel") }
                MenuRow(Mark.Bell, "消息通知", true) { open("notices") }
            }
        }
        item {
            Panel {
                MenuRow(Mark.Alert, "异常反馈") { open("feedback") }
                MenuRow(Mark.Chat, "我的反馈", true) { select("我的反馈") }
                MenuRow(Mark.Book, "常用地址", true) { select("常用地址") }
                MenuRow(Mark.Phone, "修改手机号", true) { select("修改手机号") }
            }
        }
        item { Panel { MenuRow(Mark.Exit, "退出登录", onClick = logout) } }
    }
}

@Composable
private fun MenuRow(mark: Mark, title: String, divider: Boolean = false, onClick: () -> Unit) {
    if (divider) HorizontalDivider(Modifier.padding(start = 46.dp))
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).background(if (mark == Mark.Exit) SoftCoral else Paper, RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center) { Glyph(mark, if (mark == Mark.Exit) DeepCoral else Ink) }
        Text(title, Modifier.weight(1f), fontSize = 15.sp, color = if (mark == Mark.Exit) DeepCoral else Ink)
        Glyph(Mark.Next, Hint, 16.dp)
    }
}

@Composable
private fun Pager(page: Int, total: Int, select: (Int) -> Unit) {
    Row {
        TextButton({ select(page - 1) }, enabled = page > 1) { Text("上一页") }
        TextButton({ select(page + 1) }, enabled = page * 10 < total) { Text("下一页") }
    }
}

@Composable
internal fun Notices(net: CubbyNetwork, logout: () -> Unit, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var page by remember { mutableIntStateOf(1) }
    var unread by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var data by remember { mutableStateOf<MeNoticesGet200Response?>(null) }
    var opened by remember { mutableStateOf<Notice?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    fun fail(e: ApiFailure) { if (!net.hasSession()) logout() else error = e.message.orEmpty() }
    // 只由用户操作发起加载。请求中更新实际页码不会再次触发 LaunchedEffect。
    LaunchedEffect(unread, refresh) {
        error = ""
        val target = page
        val onlyUnread = unread
        data = null
        try {
            val first = net.request { net.accounts.meNoticesGet(target,10,onlyUnread) }
            val last = (first.total.coerceAtLeast(1) - 1) / 10 + 1
            val actual = minOf(target,last)
            data = if (first.total > 0 && actual < target && first.items.isEmpty()) {
                net.request { net.accounts.meNoticesGet(actual,10,onlyUnread) }
            } else first
            page = actual
        } catch (e: ApiFailure) { fail(e) }
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader("消息通知", back)
        Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice("全部", !unread) { unread = false; page = 1; refresh++ }
            Choice("只看未读", unread) { unread = true; page = 1; refresh++ }
        }
        if (error.isNotEmpty()) Caption(error, Modifier.padding(horizontal = 20.dp), Tone.Rose.text)
        LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (data?.items?.isEmpty() == true) item { Caption("暂无消息") }
            data?.items?.groupBy { it.createdTime.orEmpty().take(10) }?.forEach { (date, list) ->
                item { Caption(date, Modifier.padding(start = 4.dp, top = 6.dp)) }
                items(list) { notice ->
                    val title = notice.title.orEmpty()
                    val (mark, tone) = when {
                        "支付" in title -> Mark.Wallet to Tone.Brand
                        "提醒" in title || "滞留" in title -> Mark.History to Tone.Sun
                        "反馈" in title -> Mark.Chat to Tone.Sky
                        "揽收" in title || "寄件" in title -> Mark.Send to Tone.Leaf
                        else -> Mark.Box to Tone.Brand
                    }
                    Panel(onClick = {
                        notice.messageId?.let { id ->
                            scope.launch {
                                try {
                                    opened = net.request { net.accounts.meNoticesMessageIdReadPost(id.toInt()) }
                                    refresh++
                                } catch (e: ApiFailure) { fail(e) }
                            }
                        }
                    }) {
                        Row(Modifier.padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(40.dp).background(tone.fill, RoundedCornerShape(13.dp)),
                                contentAlignment = Alignment.Center) {
                                Glyph(mark, tone.text)
                                if (notice.readTime == null) Box(Modifier.align(Alignment.TopEnd)
                                    .size(9.dp).background(Coral, CircleShape))
                            }
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(title, Modifier.weight(1f), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    Caption(notice.createdTime.orEmpty().drop(11).take(5), color = Hint)
                                }
                                Caption(notice.content.orEmpty().take(45), Modifier.padding(top = 5.dp))
                            }
                        }
                    }
                }
            }
            if ((data?.total ?: 0) > 10) item { Pager(page, data?.total ?: 0) { page = it; refresh++ } }
        }
    }
    opened?.let { notice ->
        AlertDialog(onDismissRequest = { opened = null }, title = { Text(notice.title.orEmpty()) },
            text = { Text(notice.content.orEmpty()) },
            confirmButton = { TextButton({ opened = null }) { Text("关闭") } })
    }
}
