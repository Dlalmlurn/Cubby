package cn.cubby.student.returns

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.apis.IApi
import cn.cubby.generated.models.MyParcel
import cn.cubby.generated.models.RefusalInput
import cn.cubby.generated.models.WithdrawalInput
import java.io.IOException
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

@Composable
internal fun ParcelDetail(
    network: CubbyNetwork, parcelId: String?, logout: () -> Unit, back: () -> Unit,
    feedback: (String) -> Unit, open: (String) -> Unit,
) {
    val api = remember(network) { network.retrofit.create(IApi::class.java) }
    val scope = rememberCoroutineScope()
    var tab by remember { mutableStateOf("READY") }
    var page by remember { mutableIntStateOf(1) }
    var total by remember { mutableIntStateOf(0) }
    var parcels by remember { mutableStateOf(emptyList<MyParcel>()) }
    var selected by remember { mutableStateOf<MyParcel?>(null) }
    var message by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var submitting by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var confirmRefusal by remember { mutableStateOf(false) }
    var confirmWithdraw by remember { mutableStateOf(false) }

    fun fail(e: ApiFailure) {
        if (!network.hasSession()) logout() else message = e.message.orEmpty()
    }

    suspend fun reload(parcelId: String) {
        selected = network.request { network.accounts.meParcelsParcelIdGet(parcelId) }
    }

    LaunchedEffect(parcelId, tab, page, refresh) {
        loading = true
        try {
            if (parcelId != null) {
                reload(parcelId)
                return@LaunchedEffect
            }
            val result = network.request { network.accounts.meParcelsGet(page, 10, tab) }
            total = result.total
            parcels = result.items
        } catch (e: ApiFailure) {
            fail(e)
        } finally {
            loading = false
        }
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
                        JSONObject(raw)
                    } catch (_: JSONException) {
                        null
                    }
                    throw ApiFailure(
                        (error?.opt("code") as? String)?.takeIf { it.isNotBlank() } ?: response.code().toString(),
                        (error?.opt("message") as? String)?.takeIf { it.isNotBlank() } ?: "请求失败，请重试！",
                    )
                }
                val receipt = response.body() ?: throw ApiFailure("EMPTY", "服务返回空结果")
                message = if (response.code() == 201) "拒收申请已提交，工作人员将尽快处理"
                else "已受理拒收申请，请查看原申请！"
                try {
                    reload(parcel.parcelId)
                } catch (e: ApiFailure) {
                    selected = parcel.copy(pendingRefusalRequestId = receipt.requestId)
                    fail(e)
                }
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
        val action = parcel.refusalAction() as? RefusalAction.Withdraw ?: return
        if (submitting) return
        submitting = true
        scope.launch {
            try {
                val result = network.request {
                    api.parcelsParcelIdRefusalWithdrawalPost(
                        parcel.parcelId, WithdrawalInput(confirmed = true, requestId = action.requestId),
                    )
                }
                message = "拒收申请已撤回：" + withdrawStatus(result.status.value) + "，位置：" + result.location +
                    (result.pickupCode?.let { "，取件码：" + it } ?: "")
                try {
                    reload(parcel.parcelId)
                } catch (e: ApiFailure) {
                    selected = parcel.copy(pendingRefusalRequestId = null)
                    fail(e)
                }
            } catch (e: ApiFailure) {
                fail(e)
            } catch (e: IOException) {
                message = "无法连接驿站，请检查网络！"
            } finally {
                submitting = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader(if (parcelId == null) "全部包裹" else "包裹详情", back) {
            RoundAction(Mark.Refresh, "刷新", !loading && !submitting) { refresh++ }
        }
        if (message.isNotEmpty()) Caption(message, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), DeepCoral)
        if (parcelId == null) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("READY" to "待取", "OUT" to "已出库", "RETURNED" to "已退回").forEach { (key, label) ->
                    Choice(label, tab == key) { tab = key; page = 1 }
                }
            }
        }
        val current = selected
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                loading -> item { CircularProgressIndicator() }
                parcelId == null -> {
                    if (parcels.isEmpty()) item { Caption("暂无包裹") }
                    items(parcels, key = { it.parcelId }) { p ->
                        Panel(onClick = { open(p.parcelId) }) {
                            Row(Modifier.padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CarrierLogo(p.carrierName.orEmpty())
                                Column(Modifier.weight(1f)) {
                                    Text(p.carrierName.orEmpty() + " · " + p.waybillNo.orEmpty())
                                    Caption(p.pickupCode ?: p.parcelId)
                                    Caption((p.currentLocation ?: parcelStatusLabel(p.parcelStatus)) + " · 入库 " + readable(p.inboundTime))
                                }
                                Glyph(Mark.Next, Hint)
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
                current != null -> {
                    item { ParcelTicket(current) }
                    item {
                        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Heading("入库照片", Modifier.weight(1f))
                            if (current.packagingStatus == 1) Pill("入库时破损", Tone.Rose) else Pill("外包装完好", Tone.Leaf)
                        }
                    }
                    item {
                        Panel {
                            Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(Modifier.size(54.dp).background(Paper, RoundedCornerShape(14.dp)),
                                    contentAlignment = Alignment.Center) { Glyph(Mark.Photo, Secondary, 26.dp) }
                                Column {
                                    val count = current.photoRefs?.size ?: 0
                                    Text(if (count == 0) "暂无入库照片" else "已留存 $count 张入库照片", fontSize = 15.sp)
                                    Caption("如需核对，请联系驿站工作人员")
                                }
                            }
                        }
                    }
                    item {
                        Caption(when (current.refusalAction()) {
                            RefusalAction.Unavailable -> when (current.parcelStatus) {
                                2 -> "包裹已出库，无法申请拒收。"
                                3 -> "包裹已退回，无法申请拒收。"
                                else -> "当前状态无法申请拒收。"
                            }
                            RefusalAction.StaffOnly -> "包裹尚未上架，请联系工作人员代办拒收。"
                            RefusalAction.Apply -> "已上架的在库包裹可申请拒收。工作人员受理后，交接前仍可撤回。"
                            is RefusalAction.Withdraw -> "已受理拒收申请，交接前可撤回。撤回不改变占用，已超期的按超期办理。"
                        }, Modifier.padding(4.dp))
                    }
                }
            }
        }
        if (current != null && !loading) Footer {
            Action("异常反馈", Modifier.weight(1f), !submitting, Paper) { feedback(current.parcelId) }
            when (current.refusalAction()) {
                RefusalAction.Apply -> Action("申请拒收", Modifier.weight(1f), !submitting) { confirmRefusal = true }
                is RefusalAction.Withdraw -> Action("撤回拒收", Modifier.weight(1f), !submitting) { confirmWithdraw = true }
                else -> Unit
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

internal sealed interface RefusalAction {
    data object Unavailable : RefusalAction
    data object StaffOnly : RefusalAction
    data object Apply : RefusalAction
    data class Withdraw(val requestId: Long) : RefusalAction
}

internal fun MyParcel.refusalAction(): RefusalAction = when {
    parcelStatus != 0 -> RefusalAction.Unavailable
    currentLocation == null -> RefusalAction.StaffOnly
    else -> pendingRefusalRequestId?.let { RefusalAction.Withdraw(it) } ?: RefusalAction.Apply
}

internal fun parcelStatusSummary(parcelStatus: Int?, currentLocation: String?): String {
    val status = "状态：" + parcelStatusLabel(parcelStatus)
    return if (parcelStatus == 0) "$status · 当前位置：${currentLocation ?: "待上架"}" else status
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

@Composable
private fun ParcelTicket(parcel: MyParcel) {
    Panel(radius = 24.dp, padding = 0.dp) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CarrierLogo(parcel.carrierName.orEmpty(), small = true)
                Text(parcel.carrierName.orEmpty(), Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Pill(parcelStatusLabel(parcel.parcelStatus))
            }
            Spacer(Modifier.height(18.dp))
            parcel.pickupCode?.let { cn.cubby.student.PickupNumber(it, 44) } ?: Text(parcel.parcelId)
            if (parcel.parcelStatus == 0) Caption(parcel.currentLocation ?: "待上架", Modifier.padding(top = 6.dp))
        }
        androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(1.dp)) {
            val inset = 18.dp.toPx()
            drawLine(Color(0xFFDDD5CC), androidx.compose.ui.geometry.Offset(inset, center.y),
                androidx.compose.ui.geometry.Offset(size.width - inset, center.y), 1.dp.toPx(),
                pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
            drawCircle(Paper, 9.dp.toPx(), center.copy(x = 0f))
            drawCircle(Paper, 9.dp.toPx(), center.copy(x = size.width))
        }
        Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
            DetailRow("运单号", parcel.waybillNo.orEmpty(), divider = false)
            DetailRow("入库时间", readable(parcel.inboundTime))
            DetailRow("保管至", readable(parcel.expireTime))
            if (parcel.parcelStatus == 3) {
                DetailRow("退回原因", returnReasonLabel(parcel.returnReason))
                DetailRow("退回时间", readable(parcel.returnTime))
            }
        }
    }
}
