package cn.cubby.student.account

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.*
import cn.cubby.generated.apis.DApi
import cn.cubby.generated.models.*
import kotlinx.coroutines.launch
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.GET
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
internal fun Profile(net: CubbyNetwork, logout: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var stats by remember { mutableStateOf("") }
    var number by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var section by remember { mutableStateOf("取件记录") }
    var rows by remember { mutableStateOf(emptyList<String>()) }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    fun failure(e: ApiFailure) {
        if (!net.hasSession()) logout() else message = e.message.orEmpty()
    }
    LaunchedEffect(Unit) {
        try {
            name = net.request { net.accounts.meGet() }.label()
            val pending = net.request { net.accounts.meParcelsGet(1, 1, "READY") }.total
            val count = net.request { net.accounts.meFeedbacksGet(1, 1) }.total
            stats = "待取 $pending 件　反馈 $count 条"
            val orders = net.retrofit.create(OrderCounts::class.java)
            val active = net.request { orders.count(0) }.total + net.request { orders.count(1) }.total
            stats += "　进行中订单 $active 笔"
        } catch (e: ApiFailure) { if (name.isEmpty() || !net.hasSession()) failure(e) }
    }
    LaunchedEffect(section, page) {
        rows = emptyList()
        total = 0
        try {
            when (section) {
                "取件记录" -> {
                    val data = net.request { net.accounts.mePickupsGet(page, 10) }
                    total = data.total
                    rows = data.items.map {
                        val how = when {
                            it.confirmedLost == true -> "确认丢失"
                            it.pickupMethod == 3 -> "补登"
                            it.pickupMethod == 0 -> "自助取件"
                            else -> "柜台取件"
                        }
                        val who = when (it.pickerRelation) { 0 -> "本人"; 1 -> "代取"; else -> "关系未知" }
                        "$how · $who　" + it.registerTime.take(16).replace('T',' ') + "\n" + it.parcel?.waybillNo.orEmpty()
                    }
                }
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
                    name = net.request { net.accounts.meMobilePut(SessionsPostRequest(number,code)) }.account.label()
                    number = ""
                    code = ""
                    message = "手机号已换绑"
                }
            } catch (e: ApiFailure) {
                if (e.code == "ORIGINAL_LOGIN_REQUIRED" || e.code == "UNAUTHORIZED") logout() else failure(e)
            } finally { busy = false }
        }
    }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(name, style = MaterialTheme.typography.headlineSmall)
            Text(stats)
            TextButton(logout) { Text("退出登录") }
            OutlinedTextField(number, { number = it }, label = { Text("新手机号") }, singleLine = true)
            OutlinedTextField(code, { code = it }, label = { Text("短信验证码") }, singleLine = true)
            Row {
                TextButton({ rebind(true) }, enabled = !busy) { Text("发送验证码") }
                Button({ rebind(false) }, enabled = !busy) { Text("换绑手机号") }
            }
            Text(message)
            Row {
                listOf("取件记录", "我的反馈", "常用地址").forEach { tab ->
                    TextButton({ section = tab; page = 1 }, enabled = tab != section) { Text(tab) }
                }
            }
        }
        if (rows.isEmpty()) item { Text("暂无记录") }
        items(rows) { Card(Modifier.fillMaxWidth()) { Text(it, Modifier.padding(14.dp)) } }
        item { Pager(page,total) { page = it } }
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
internal fun Notices(net: CubbyNetwork, logout: () -> Unit) {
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
    Text("消息通知", style = MaterialTheme.typography.headlineSmall)
    TextButton({ unread = !unread; page = 1 }) { Text(if (unread) "显示全部" else "只看未读") }
    if (error.isNotEmpty()) Text(error)
    LazyColumn(Modifier.fillMaxWidth()) {
        if (data?.items?.isEmpty() == true) item { Text("暂无消息") }
        data?.items?.groupBy { it.createdTime.orEmpty().take(10) }?.forEach { (date, list) ->
            item { Text(date, Modifier.padding(vertical = 8.dp)) }
            items(list) { notice ->
                TextButton(onClick = {
                    val id = notice.messageId ?: return@TextButton
                    scope.launch {
                        try {
                            opened = net.request { net.accounts.meNoticesMessageIdReadPost(id.toInt()) }
                            refresh++
                        } catch (e: ApiFailure) { fail(e) }
                    }
                }) {
                    Column(Modifier.fillMaxWidth()) {
                        Text((if (notice.readTime == null) "● 未读　" else "") + notice.title.orEmpty())
                        Text(notice.content.orEmpty().take(45))
                    }
                }
            }
        }
        item { Pager(page,data?.total ?: 0) { page = it; refresh++ } }
    }
    opened?.let { notice ->
        AlertDialog(onDismissRequest = { opened = null }, title = { Text(notice.title.orEmpty()) },
            text = { Text(notice.content.orEmpty()) },
            confirmButton = { TextButton({ opened = null }) { Text("关闭") } })
    }
}
