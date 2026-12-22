package cn.cubby.student.returns

import androidx.compose.foundation.clickable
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
import cn.cubby.generated.apis.IApi
import cn.cubby.generated.models.MyParcel
import cn.cubby.generated.models.RefusalInput
import cn.cubby.generated.models.WithdrawalInput
import java.io.IOException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class RefusalError(val code: String, val message: String)

private val errorJson = Json { ignoreUnknownKeys = true }

@Composable
internal fun ParcelDetail(network: CubbyNetwork, logout: () -> Unit) {
    val api = remember(network) { network.retrofit.create(IApi::class.java) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("READY") }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    var parcels by remember { mutableStateOf(emptyList<MyParcel>()) }
    var selected by remember { mutableStateOf<MyParcel?>(null) }
    var requestId by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var submitting by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var confirmRefusal by remember { mutableStateOf(false) }
    var confirmWithdraw by remember { mutableStateOf(false) }

    fun fail(e: ApiFailure) {
        if (!network.hasSession()) logout() else message = e.message.orEmpty()
    }

    LaunchedEffect(tab, page, refresh) {
        loading = true
        try {
            val result = network.request { network.accounts.meParcelsGet(page, 10, tab) }
            total = result.total
            parcels = result.items
        } catch (e: ApiFailure) {
            fail(e)
        } finally {
            loading = false
        }
    }

    fun reload(parcelId: String) {
        scope.launch {
            try {
                selected = network.request { network.accounts.meParcelsParcelIdGet(parcelId) }
            } catch (e: ApiFailure) {
                fail(e)
            }
        }
    }

    fun open(parcel: MyParcel) {
        message = ""
        requestId = null
        reload(parcel.parcelId)
    }

    fun applyRefusal(parcel: MyParcel) {
        if (submitting) return
        submitting = true
        scope.launch {
            try {
                val response = api.parcelsParcelIdRefusalPost(parcel.parcelId, RefusalInput(confirmed = true))
                if (!response.isSuccessful) {
                    val raw = response.errorBody()?.string().orEmpty()
                    val error = try {
                        errorJson.decodeFromString<RefusalError>(raw)
                    } catch (ignored: Exception) {
                        null
                    }
                    throw ApiFailure(error?.code ?: response.code().toString(), error?.message ?: "请求失败，请重试！")
                }
                val receipt = response.body() ?: throw ApiFailure("EMPTY", "服务返回空结果")
                message = if (response.code() == 201) "拒收申请已提交，工作人员将尽快处理"
                else "已受理拒收申请，请查看原申请！"
                requestId = receipt.requestId
                selected = network.request { network.accounts.meParcelsParcelIdGet(parcel.parcelId) }
                refresh++
            } catch (e: ApiFailure) {
                fail(e)
            } catch (e: IOException) {
                message = "无法连接驿站，请检查网络！"
            } finally {
                submitting = false
            }
        }
    }

    fun withdraw(parcel: MyParcel) {
        val id = requestId ?: return
        if (submitting) return
        submitting = true
        scope.launch {
            try {
                val result = network.request {
                    api.parcelsParcelIdRefusalWithdrawalPost(
                        parcel.parcelId, WithdrawalInput(confirmed = true, requestId = id),
                    )
                }
                message = "拒收申请已撤回：" + withdrawStatus(result.status.value) + "，位置：" + result.location +
                    (result.pickupCode?.let { "，取件码：" + it } ?: "")
                requestId = null
                selected = network.request { network.accounts.meParcelsParcelIdGet(parcel.parcelId) }
                refresh++
            } catch (e: ApiFailure) {
                fail(e)
            } catch (e: IOException) {
                message = "无法连接驿站，请检查网络！"
            } finally {
                submitting = false
            }
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("包裹详情", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (selected != null) {
            TextButton({ selected = null; message = "" }, enabled = !submitting) { Text("返回列表") }
        }
        TextButton(logout) { Text("退出") }
    }
    if (message.isNotEmpty()) Text(message, Modifier.padding(vertical = 6.dp))
    val current = selected
    if (current == null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("READY" to "待取", "OUT" to "已出库", "RETURNED" to "已退回").forEach { (key, label) ->
                FilterChip(selected = tab == key, onClick = { tab = key; page = 1 }, label = { Text(label) })
            }
        }
        when {
            loading -> CircularProgressIndicator()
            parcels.isEmpty() -> Text("暂无包裹", Modifier.padding(top = 48.dp))
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(parcels, key = { it.parcelId }) { parcel ->
                    Card(Modifier.fillMaxWidth().clickable { open(parcel) }) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(parcel.carrierName.orEmpty() + "　" + parcel.waybillNo.orEmpty())
                            Text(parcel.pickupCode ?: parcel.parcelId)
                            Text(
                                (parcel.currentLocation ?: parcelStatusLabel(parcel.parcelStatus)) +
                                    " · 入库 " + readable(parcel.inboundTime)
                            )
                        }
                    }
                }
                item {
                    Row {
                        TextButton({ page-- }, enabled = page > 1) { Text("上一页") }
                        TextButton({ page++ }, enabled = page * 10 < total) { Text("下一页") }
                    }
                }
            }
        }
    } else {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(current.carrierName.orEmpty() + "　" + current.waybillNo.orEmpty(),
                            style = MaterialTheme.typography.titleMedium)
                        Text(current.pickupCode ?: current.parcelId, style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.primary)
                        Text("状态：" + parcelStatusLabel(current.parcelStatus) +
                            " · 当前位置：" + (current.currentLocation ?: "待上架"))
                        Text("入库时间：" + readable(current.inboundTime))
                        Text("保管截止：" + readable(current.expireTime))
                        Text("外包装：" + (if (current.packagingStatus == 1) "破损" else "完好") +
                            " · 入库照片 " + (current.photoRefs?.size ?: 0) + " 张（由工作人员查阅）")
                        if (current.parcelStatus == 3) {
                            Text("退回原因：" + returnReasonLabel(current.returnReason) +
                                " · 退回时间：" + readable(current.returnTime))
                        }
                    }
                }
            }
            item {
                when {
                    current.parcelStatus != 0 -> Text(
                        if (current.parcelStatus == 2) "包裹已出库，无法申请拒收。" else "包裹已退回，无法申请拒收。"
                    )
                    current.currentLocation == null -> Text("包裹尚未上架，请联系工作人员代办拒收。")
                    requestId == null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("已上架在库的包裹可从本人账户申请拒收；受理后待交接，交接前可撤回。")
                        Button({ confirmRefusal = true }, enabled = !submitting) { Text("申请拒收") }
                    }
                    else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("已受理拒收申请，交接前可撤回；撤回不改变占用，已超期的按超期办理。")
                        OutlinedButton({ confirmWithdraw = true }, enabled = !submitting) { Text("撤回拒收") }
                    }
                }
            }
        }
    }
    if (confirmRefusal) {
        AlertDialog(
            onDismissRequest = { confirmRefusal = false },
            title = { Text("申请拒收") },
            text = { Text("确认拒收该包裹？受理后待交接，交接前可撤回。") },
            confirmButton = {
                TextButton({ confirmRefusal = false; selected?.let { applyRefusal(it) } }) { Text("确认拒收") }
            },
            dismissButton = { TextButton({ confirmRefusal = false }) { Text("取消") } },
        )
    }
    if (confirmWithdraw) {
        AlertDialog(
            onDismissRequest = { confirmWithdraw = false },
            title = { Text("撤回拒收") },
            text = { Text("确认撤回本次拒收申请？撤回后恢复在库待取。") },
            confirmButton = {
                TextButton({ confirmWithdraw = false; selected?.let { withdraw(it) } }) { Text("确认撤回") }
            },
            dismissButton = { TextButton({ confirmWithdraw = false }) { Text("取消") } },
        )
    }
}

private fun parcelStatusLabel(status: Int?) = when (status) {
    0 -> "在库待取"
    2 -> "已出库"
    3 -> "已退回"
    else -> "—"
}

private fun returnReasonLabel(reason: Int?) = when (reason) {
    0 -> "超期"
    1 -> "拒收"
    else -> "—"
}

private fun withdrawStatus(value: String) = when (value) {
    "IN_STOCK" -> "在库待取"
    "OVERDUE" -> "已超期"
    "INVESTIGATING" -> "调查中"
    else -> value
}

private fun readable(time: String?) = time?.take(16)?.replace('T', ' ') ?: "—"
