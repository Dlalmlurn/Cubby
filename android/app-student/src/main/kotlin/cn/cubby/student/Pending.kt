package cn.cubby.student

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.models.MyParcel
import java.time.*

@Composable
internal fun Pending(network: CubbyNetwork, logout: () -> Unit, open: (String) -> Unit, parcel: (String) -> Unit) {
    var station by remember { mutableStateOf("") }
    var unread by remember { mutableStateOf(0) }
    var parcels by remember { mutableStateOf(emptyList<MyParcel>()) }
    var error by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    val now = remember(loading) { ZonedDateTime.now(ZoneId.of("Asia/Shanghai")) }
    LaunchedEffect(loading) {
        if (!loading) return@LaunchedEffect
        error = ""
        try {
            station = network.request { network.accounts.stationGet() }.name
            val ready = mutableListOf<MyParcel>()
            var page = 1
            while (true) {
                val result = network.request { network.accounts.meParcelsGet(page, 100, "READY") }
                ready.addAll(result.items)
                if (ready.size >= result.total || result.items.isEmpty()) break
                page++
            }
            parcels = ready.distinctBy { it.parcelId }
            try {
                unread = network.request { network.accounts.meNoticesGet(1, 1, true) }.total
            } catch (failure: ApiFailure) {
                if (!network.hasSession()) logout() // 消息暂不可用时仍显示已加载的包裹。
            }
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally {
            loading = false
        }
    }

    LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(Mark.Pin, Coral)
                Text(station, Modifier.weight(1f).padding(start = 6.dp), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                RoundAction(Mark.Refresh, "刷新", !loading) { loading = true }
                RoundAction(Mark.Bell, "消息通知", dot = unread > 0) { open("notices") }
            }
        }
        item {
            val today = parcels.count { it.inboundTime?.startsWith(now.toLocalDate().toString()) == true }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Coral).drawBehind {
                drawCircle(Color.White.copy(alpha = .1f), 115.dp.toPx(),
                    Offset(size.width - 65.dp.toPx(), size.height - 25.dp.toPx()))
                drawCircle(Color.White.copy(alpha = .08f), 60.dp.toPx(), Offset(size.width - 100.dp.toPx(), 0f))
            }.padding(horizontal = 22.dp, vertical = 18.dp)) {
                Text("待取包裹", color = Color.White, fontSize = 14.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f)) {
                        Text(if (loading && parcels.isEmpty()) "–" else parcels.size.toString(),
                            Modifier.alignByBaseline(), color = Color.White, fontSize = 64.sp, fontWeight = FontWeight.Bold)
                        Text(" 件", Modifier.alignByBaseline(), color = Color.White)
                    }
                    Row(Modifier.clip(RoundedCornerShape(18.dp)).background(Ink).clickable { open("identity") }
                        .padding(horizontal = 16.dp).heightIn(min = 52.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(Mark.Code, Color.White, 23.dp)
                        Text("身份码", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Color.White.copy(alpha = .25f))
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Caption("今日到件  $today 件", color = Color.White)
                    Caption("未读消息  $unread 条", color = Color.White)
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Heading("待取", Modifier.weight(1f))
                Row(Modifier.clickable { open("history") }.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                    Caption("取件记录")
                    Glyph(Mark.Next, Secondary, 16.dp)
                }
            }
        }
        when {
            loading -> item { CircularProgressIndicator() }
            error.isNotEmpty() -> item { Caption(error, color = Tone.Rose.text) }
            parcels.isEmpty() -> item { Caption("暂无待取包裹") }
            else -> items(parcels, key = { it.parcelId }) { p ->
                Panel(onClick = { parcel(p.parcelId) }) {
                    val inbound = p.inboundTime?.let(OffsetDateTime::parse)
                    val hours = inbound?.let { Duration.between(it.toInstant(), now.toInstant()).toHours().coerceAtLeast(0) }
                    val expired = p.expireTime?.let { OffsetDateTime.parse(it).toInstant() < now.toInstant() } == true
                    val time = if (inbound?.toLocalDate() == now.toLocalDate()) "今天 " + p.inboundTime?.substring(11, 16)
                        else p.inboundTime?.substring(5, 16)?.replace('-', '/')?.replace('T', ' ').orEmpty()
                    Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CarrierLogo(p.carrierName.orEmpty())
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            PickupNumber(p.pickupCode.orEmpty())
                            Caption(p.carrierName.orEmpty() + " · " + time)
                        }
                        val location = p.currentLocation.orEmpty()
                        val parts = location.split(" 号货架第 ")
                        Column(Modifier.background(Paper, RoundedCornerShape(12.dp)).widthIn(min = 56.dp)
                            .padding(horizontal = 9.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Heading(parts.first())
                            parts.getOrNull(1)?.let { Caption(it) }
                        }
                    }
                    if (p.packagingStatus == 1 || expired || (hours ?: 0) >= 24) {
                        FlowRow(Modifier.padding(start = 52.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (p.packagingStatus == 1) Pill("入库时破损", Tone.Rose)
                            if (expired) Pill("已超期", Tone.Sun)
                            else if (hours != null && hours >= 24) Pill("已存放 $hours 小时", Tone.Sun)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PickupNumber(code: String, size: Int = 24) {
    Text(buildAnnotatedString {
        code.forEach { withStyle(SpanStyle(color = if (it == '-') Hint else Ink)) { append(it) } }
    }, fontWeight = FontWeight.Bold, maxLines = 1, letterSpacing = .6.sp,
        autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = size.sp))
}
