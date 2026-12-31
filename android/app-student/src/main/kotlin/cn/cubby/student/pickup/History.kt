package cn.cubby.student.pickup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.models.MyParcel
import cn.cubby.generated.models.MyPickup
import kotlinx.coroutines.launch

private data class HistoryEntry(
    val kind: String,
    val key: String,
    val time: String,
    val pickup: MyPickup? = null,
    val parcel: MyParcel? = null,
)

@Composable
internal fun History(network: CubbyNetwork, logout: () -> Unit, back: () -> Unit) {
    var filter by remember { mutableStateOf("全部") }
    var refresh by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf(emptyList<HistoryEntry>()) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var openedTitle by remember { mutableStateOf("") }
    var openedLines by remember { mutableStateOf(emptyList<String>()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(filter, refresh) {
        loading = true
        error = ""
        try {
            val pickups = if (filter == "已退回") emptyList() else collectPickups(network)
            val returned = if (filter == "已出库") emptyList() else collectReturned(network)
            entries = (pickups + returned).sortedByDescending { it.time }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally {
            loading = false
        }
    }

    fun open(entry: HistoryEntry) {
        scope.launch {
            try {
                if (entry.kind == "PICKUP") {
                    val saved = entry.pickup ?: return@launch
                    val data = network.request { network.accounts.mePickupsPickupIdGet(saved.pickupId.toString()) }
                    openedTitle = if (data.confirmedLost == true) "取件记录 · 确认丢失" else "取件记录"
                    openedLines = pickupLines(data)
                } else {
                    val saved = entry.parcel ?: return@launch
                    val data = network.request { network.accounts.meParcelsParcelIdGet(saved.parcelId) }
                    openedTitle = "退回记录"
                    openedLines = parcelLines(data)
                }
            } catch (failure: ApiFailure) {
                if (!network.hasSession()) logout() else error = failure.message.orEmpty()
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        PageHeader("取件记录", back) {
            RoundAction(Mark.Refresh, "刷新", !loading) { refresh++ }
        }
        Row(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
            .background(Color(0xFFECE7E0), RoundedCornerShape(14.dp)).padding(4.dp)) {
            listOf("全部", "已出库", "已退回").forEach { tab ->
                val selected = tab == filter
                Text(if (tab == "已出库") "已取" else tab, Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .background(if (selected) Color.White else Color.Transparent).clickable { filter = tab }
                    .padding(vertical = 9.dp), color = if (selected) Ink else Secondary, fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center)
            }
        }
        if (error.isNotEmpty()) Caption(error, Modifier.padding(horizontal = 20.dp), Tone.Rose.text)
        when {
            loading -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            entries.isEmpty() -> Caption(if (filter == "已退回") "暂无退回记录" else "暂无取件记录", Modifier.padding(24.dp))
            else -> LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                entries.groupBy { it.time.take(7) }.forEach { (month, records) ->
                    item(key = "month-$month") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(monthLabel(month), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                            Caption("${records.size} 件")
                        }
                    }
                    items(records, key = { it.key }) { entry ->
                        val pickup = entry.pickup
                        val p = pickup?.parcel ?: entry.parcel
                        val (status, tone) = when {
                            pickup == null -> (reasonLabel(p?.returnReason) + "退回") to Tone.Rose
                            pickup.confirmedLost == true -> "确认丢失" to Tone.Rose
                            pickup.pickupMethod == 3 -> "工作人员补登" to Tone.Sun
                            pickup.pickerRelation == 1 -> "非本人代取" to Tone.Sky
                            else -> relationLabel(pickup.pickerRelation) to Tone.Mute
                        }
                        Panel(onClick = { open(entry) }) {
                            Row(Modifier.padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CarrierLogo(p?.carrierName.orEmpty(), small = true)
                                Column(Modifier.weight(1f)) {
                                    Text(p?.carrierName ?: "本人代取包裹", fontWeight = FontWeight.Medium)
                                    Caption(p?.pickupCode ?: p?.waybillNo ?: methodLabel(pickup?.pickupMethod))
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(status, color = tone.text, fontSize = 14.sp)
                                    Caption(readable(entry.time).drop(5))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (openedTitle.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { openedTitle = "" },
            title = { Text(openedTitle) },
            text = { Column { openedLines.forEach { Text(it) } } },
            confirmButton = { TextButton({ openedTitle = "" }) { Text("关闭") } },
        )
    }
}

private suspend fun collectPickups(network: CubbyNetwork): List<HistoryEntry> {
    val result = mutableListOf<HistoryEntry>()
    var page = 1
    while (true) {
        val data = network.request { network.accounts.mePickupsGet(page, 100) }
        data.items.forEach { item ->
            result += HistoryEntry("PICKUP", "P" + item.pickupId, item.registerTime, pickup = item)
        }
        if (result.size >= data.total || data.items.isEmpty()) break
        page++
    }
    return result
}

private suspend fun collectReturned(network: CubbyNetwork): List<HistoryEntry> {
    val result = mutableListOf<HistoryEntry>()
    var page = 1
    while (true) {
        val data = network.request { network.accounts.meParcelsGet(page, 100, "RETURNED") }
        data.items.forEach { parcel ->
            val time = parcel.returnTime ?: return@forEach
            result += HistoryEntry("RETURNED", "R" + parcel.parcelId, time, parcel = parcel)
        }
        if (result.size >= data.total || data.items.isEmpty()) break
        page++
    }
    return result
}

private fun pickupLines(item: MyPickup): List<String> {
    val lines = mutableListOf<String>()
    lines += "取件时间：" + readable(item.registerTime)
    lines += "取件方式：" + methodLabel(item.pickupMethod)
    lines += "取件关系：" + relationLabel(item.pickerRelation)
    if (item.confirmedLost == true) lines += "该件已确认丢失，不记实际交付。"
    item.parcel?.let { parcel ->
        lines += "快递公司：" + parcel.carrierName.orEmpty()
        lines += "运单号：" + parcel.waybillNo.orEmpty()
        parcel.inboundTime?.let { lines += "入库时间：" + readable(it) }
        if (parcel.packagingStatus == 1) lines += "外包装：破损"
    }
    return lines
}

private fun parcelLines(parcel: MyParcel): List<String> {
    val lines = mutableListOf<String>()
    lines += "快递公司：" + parcel.carrierName.orEmpty()
    lines += "运单号：" + parcel.waybillNo.orEmpty()
    lines += "退回原因：" + reasonLabel(parcel.returnReason)
    lines += "退回时间：" + readable(parcel.returnTime)
    parcel.inboundTime?.let { lines += "入库时间：" + readable(it) }
    if (parcel.packagingStatus == 1) lines += "外包装：破损"
    return lines
}

private fun methodLabel(method: Int?) = when (method) {
    0 -> "自助扫码"
    1 -> "工作人员扫码"
    3 -> "工作人员补登"
    else -> "—"
}

private fun relationLabel(relation: Int?) = when (relation) {
    0 -> "本人取件"
    1 -> "非本人代取"
    else -> "关系未知"
}

private fun reasonLabel(reason: Int?) = when (reason) {
    0 -> "超期"
    1 -> "拒收"
    else -> "—"
}

private fun readable(time: String?) = time?.take(16)?.replace('T', ' ') ?: "—"

private fun monthLabel(month: String) = month.replace("-", " 年 ") + " 月"
