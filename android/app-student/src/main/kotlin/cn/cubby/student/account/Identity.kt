package cn.cubby.student.account

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.*
import cn.cubby.generated.models.*
import java.time.Duration
import java.time.DateTimeException
import java.time.OffsetDateTime
import kotlinx.coroutines.delay

// Code 128 的标准条空宽度表，最后一项为停止符。
private val widths = "212222 222122 222221 121223 121322 131222 122213 122312 132212 221213 221312 231212 112232 122132 122231 113222 123122 123221 223211 221132 221231 213212 223112 312131 311222 321122 321221 312212 322112 322211 212123 212321 232121 111323 131123 131321 112313 132113 132311 211313 231113 231311 112133 112331 132131 113123 113321 133121 313121 211331 231131 213113 213311 213131 311123 311321 331121 312113 312311 332111 314111 221411 431111 111224 111422 121124 121421 141122 141221 112214 112412 122114 122411 142112 142211 241211 221114 413111 241112 134111 111242 121142 121241 114212 124112 124211 411212 421112 421211 212141 214121 412121 111143 111341 131141 114113 114311 411113 411311 113141 114131 311141 411131 211412 211214 211232 2331112".split(' ')

@Composable
private fun Barcode(value: String) {
    val symbols = remember(value) {
        val data = value.map { it.code - 32 }
        val check = (104 + data.mapIndexed { i, n -> (i + 1) * n }.sum()) % 103
        (listOf(104) + data + listOf(check, 106)).joinToString("") { widths[it] }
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

internal fun Account.label() = userName.orEmpty() + "　" + mobile.orEmpty().replaceRangeSafe()

private fun String.replaceRangeSafe() = if (length == 11) replaceRange(3, 7, "****") else ""

@Composable
internal fun Identity(net: CubbyNetwork, logout: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }
    var parcels by remember { mutableStateOf(emptyList<MyParcel>()) }
    var error by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        error = ""
        code = ""
        try {
            name = net.request { net.accounts.meGet() }.label()
            val ready = mutableListOf<MyParcel>()
            var page = 1
            do {
                val result = net.request { net.accounts.meParcelsGet(page++, 100, "READY") }
                ready.addAll(result.items)
            } while (result.items.isNotEmpty() && ready.size < result.total)
            parcels = ready
            while (true) {
                val start = SystemClock.elapsedRealtime()
                val ticket = net.request { net.accounts.meIdentityCodePost() }
                val lifetime = Duration.between(OffsetDateTime.parse(ticket.issuedAt),
                    OffsetDateTime.parse(ticket.expiresAt))
                if (lifetime < Duration.ofSeconds(1) || lifetime > Duration.ofSeconds(60)) {
                    throw DateTimeException("Invalid pickup code lifetime")
                }
                val end = start + lifetime.toMillis()
                if (end <= SystemClock.elapsedRealtime()) {
                    error = "身份码已过期，请刷新"
                    return@LaunchedEffect
                }
                code = ticket.identityCode
                while (true) {
                    val left = end - SystemClock.elapsedRealtime()
                    if (left <= 0) break
                    seconds = ((left + 999) / 1000).toInt()
                    delay(minOf(left, 1000L))
                }
                code = ""
            }
        } catch (e: DateTimeException) {
            code = ""
            error = "身份码时间异常，请刷新"
        } catch (e: ApiFailure) {
            if (!net.hasSession()) logout() else error = e.message.orEmpty()
        }
    }
    Text("取件身份码", style = MaterialTheme.typography.headlineSmall)
    Text(name, Modifier.padding(12.dp))
    when {
        error.isNotEmpty() -> Text(error, color = MaterialTheme.colorScheme.error)
        code.isEmpty() -> CircularProgressIndicator()
        else -> {
            Barcode(code)
            Text("${seconds} 秒后自动刷新 · 代取请出示本人身份码")
        }
    }
    TextButton({ refresh++ }) { Text("刷新身份码") }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(parcels) { p ->
            Card(Modifier.fillMaxWidth()) {
                Text(p.pickupCode.orEmpty(), Modifier.padding(12.dp), style = MaterialTheme.typography.titleLarge)
                Text(p.carrierName.orEmpty() + " · " + p.currentLocation.orEmpty(), Modifier.padding(12.dp))
            }
        }
    }
}
