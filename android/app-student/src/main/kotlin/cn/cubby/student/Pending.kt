package cn.cubby.student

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
import cn.cubby.generated.models.MyParcel
import java.time.*

@Composable
internal fun Pending(network: CubbyNetwork, logout: () -> Unit) {
    var station by remember { mutableStateOf("") }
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
        } catch (failure: ApiFailure) {
            if (!network.hasSession()) logout() else error = failure.message.orEmpty()
        } finally {
            loading = false
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(station, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton({ loading = true }, enabled = !loading) { Text("刷新") }
        TextButton(logout) { Text("退出") }
    }
    when {
        loading -> CircularProgressIndicator()
        error.isNotEmpty() -> Text(error, color = MaterialTheme.colorScheme.error)
        parcels.isEmpty() -> Text("暂无待取包裹", Modifier.padding(top = 48.dp))
        else -> {
            val today = parcels.count { it.inboundTime?.startsWith(now.toLocalDate().toString()) == true }
            Text("待取 ${parcels.size} 件 · 其中今日到件 $today 件", Modifier.fillMaxWidth().padding(vertical = 16.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(parcels, key = { it.parcelId }) { parcel ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(parcel.carrierName.orEmpty() + if (parcel.packagingStatus == 1) " · 外包装破损" else "")
                            Text(parcel.pickupCode.orEmpty(), style = MaterialTheme.typography.headlineLarge,
                                color = MaterialTheme.colorScheme.primary)
                            Text(parcel.currentLocation.orEmpty())
                            parcel.inboundTime?.let { value ->
                                val inbound = OffsetDateTime.parse(value)
                                val hours = Duration.between(inbound.toInstant(), now.toInstant()).toHours().coerceAtLeast(0)
                                Text("入库 ${value.take(16).replace('T', ' ')} · 已存放 $hours 小时",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
