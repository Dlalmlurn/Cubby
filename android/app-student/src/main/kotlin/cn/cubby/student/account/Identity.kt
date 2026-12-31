package cn.cubby.student.account

import android.os.SystemClock
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.*
import cn.cubby.core.ui.*
import cn.cubby.generated.models.*
import java.time.DateTimeException
import java.time.Duration
import java.time.OffsetDateTime
import kotlinx.coroutines.delay

// Code 128 的标准条空宽度表，最后一项为停止符。
private val widths = "212222 222122 222221 121223 121322 131222 122213 122312 132212 221213 221312 231212 112232 122132 122231 113222 123122 123221 223211 221132 221231 213212 223112 312131 311222 321122 321221 312212 322112 322211 212123 212321 232121 111323 131123 131321 112313 132113 132311 211313 231113 231311 112133 112331 132131 113123 113321 133121 313121 211331 231131 213113 213311 213131 311123 311321 331121 312113 312311 332111 314111 221411 431111 111224 111422 121124 121421 141122 141221 112214 112412 122114 122411 142112 142211 241211 221114 413111 241112 134111 111242 121142 121241 114212 124112 124211 411212 421112 421211 212141 214121 412121 111143 111341 131141 114113 114311 411113 411311 113141 114131 311141 411131 211412 211214 211232 2331112".split(' ')

@Composable
internal fun Barcode(value: String, height: Int = 124) {
    if (!value.all { it.code in 32..126 }) return
    val symbols = remember(value) {
        val data = value.map { it.code - 32 }
        val check = (104 + data.mapIndexed { i, n -> (i + 1) * n }.sum()) % 103
        (listOf(104) + data + listOf(check, 106)).map { widths[it] }
    }
    Canvas(Modifier.fillMaxWidth().height(height.dp).background(Color.White)) {
        // 同一符号的 11 个模块固定占整数像素。逐符号从零取整，避免长码累计误差。
        // 停止符多占两个模块，左右各留至少十个模块的静区。
        val modules = symbols.size * 11 + 2
        val available = size.width * 11 / (modules + 20)
        val cell = when {
            available >= 22 -> available.toInt()
            available >= 19 -> 19
            available >= 17 -> 17
            else -> 11
        }
        val scale = cell / 11f
        val start = kotlin.math.round((size.width - modules * scale) / 2)
        symbols.forEachIndexed { index, pattern ->
            val origin = start + index * cell
            var x = 0
            pattern.forEachIndexed { i, c ->
                val end = x + c.digitToInt()
                if (i % 2 == 0) {
                    val left = kotlin.math.round(x * scale)
                    drawRect(Color.Black, Offset(origin + left, 0f), Size(kotlin.math.round(end * scale) - left, size.height))
                }
                x = end
            }
        }
    }
}

internal fun String.maskMobile() = if (length == 11) take(3) + " **** " + takeLast(4) else ""

@Composable
internal fun Avatar(name: String, large: Boolean = false) {
    Box(Modifier.size(if (large) 60.dp else 36.dp).background(SoftCoral, CircleShape),
        contentAlignment = Alignment.Center) {
        Text(name.take(1).ifBlank { "我" }, color = DeepCoral, fontWeight = FontWeight.Bold,
            fontSize = if (large) 24.sp else 16.sp)
    }
}

@Composable
internal fun Identity(net: CubbyNetwork, logout: () -> Unit, back: () -> Unit, parcel: (String) -> Unit) {
    var code by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(0) }
    var account by remember { mutableStateOf<Account?>(null) }
    var parcels by remember { mutableStateOf(emptyList<MyParcel>()) }
    var error by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        error = ""
        code = ""
        try {
            account = net.request { net.accounts.meGet() }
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
    Column(Modifier.fillMaxSize().background(Coral)) {
        PageHeader("取件身份码", back, light = true)
        LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            item {
                Panel(radius = 28.dp, padding = 8.dp) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val name = account?.userName.orEmpty()
                        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Avatar(name)
                            Text(name.ifBlank { "同学" }, Modifier.weight(1f, fill = false), fontWeight = FontWeight.Bold)
                            Caption(account?.mobile.orEmpty().maskMobile())
                        }
                        Spacer(Modifier.height(28.dp))
                        when {
                            error.isNotEmpty() -> Caption(error, color = Tone.Rose.text)
                            code.isEmpty() -> CircularProgressIndicator()
                            else -> {
                                Barcode(code)
                                // 服务端签发的是区分大小写的完整字符串，分行只用于人眼核对。
                                val lines = code.chunked(if (code.length > 24) (code.length + 1) / 2 else code.length)
                                Text(lines.joinToString("\n"), Modifier.padding(top = 14.dp), textAlign = TextAlign.Center,
                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                    fontSize = if (code.length > 24) 15.sp else 19.sp,
                                    fontWeight = FontWeight.SemiBold, letterSpacing = if (code.length > 24) 1.sp else 3.sp)
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Row(Modifier.clip(CircleShape).background(Paper).clickable { refresh++ }
                            .padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Glyph(Mark.Refresh, Secondary, 16.dp)
                            Caption(if (code.isEmpty()) "刷新身份码" else "$seconds 秒后自动刷新")
                        }
                    }
                }
            }
            item { Caption("代取请出示本人身份码", Modifier.fillMaxWidth().padding(vertical = 6.dp)
                .wrapContentWidth(), Color.White) }
            items(parcels, key = { it.parcelId }) { p ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .16f))
                    .clickable { parcel(p.parcelId) }.padding(horizontal = 16.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(p.pickupCode.orEmpty(), Modifier.weight(1f), color = Color.White,
                        fontWeight = FontWeight.Bold, fontSize = 19.sp, letterSpacing = .5.sp)
                    Caption(p.carrierName.orEmpty().let { if (it == "EMS") it else it.take(2) } + " · " +
                        p.currentLocation.orEmpty().replace("号货架第", "号架"), color = Color.White)
                }
            }
        }
    }
}
