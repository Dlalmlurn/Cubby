package cn.cubby.student

import android.app.Application
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.navigation.compose.*
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
import cn.cubby.generated.models.SendOrder
import cn.cubby.student.account.*
import cn.cubby.student.exception.FeedbackScreen
import cn.cubby.student.pickup.History
import cn.cubby.student.returns.ParcelDetail
import cn.cubby.student.sendhandle.*
import cn.cubby.student.sendorder.*
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class CubbyApp : Application()

internal val pages = listOf(
    Page("login", "登录"),
    Page("pending", "待取首页"),
    Page("identity", "身份码"),
    Page("parcel", "包裹详情"),
    Page("feedback", "异常反馈"),
    Page("history", "取件记录"),
    Page("send", "寄件首页"),
    Page("create-order", "寄件下单"),
    Page("order", "订单详情"),
    Page("payment", "运费支付"),
    Page("tracking", "物流详情"),
    Page("profile", "个人中心"),
    Page("notices", "消息通知"),
)

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val network = CubbyNetwork(applicationContext, BuildConfig.API_URL)
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        setContent {
            CubbyTheme {
                var signedIn by remember { mutableStateOf(network.hasSession()) }
                if (signedIn) {
                    StudentNavigation(network, logout = {
                        network.logout()
                        signedIn = false
                    }) { identity ->
                        bars.isAppearanceLightStatusBars = !identity
                        bars.isAppearanceLightNavigationBars = !identity
                    }
                } else {
                    SideEffect {
                        bars.isAppearanceLightStatusBars = true
                        bars.isAppearanceLightNavigationBars = true
                    }
                    Login(network) { signedIn = true }
                }
            }
        }
    }
}

private val tabs = mapOf("pending" to ("待取" to Mark.Box), "send" to ("寄件" to Mark.Send),
    "profile" to ("我的" to Mark.User))

@Composable
private fun StudentNavigation(network: CubbyNetwork, logout: () -> Unit, setBars: (Boolean) -> Unit) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route?.substringBefore('?') ?: "pending"
    val identity = route == "identity"
    SideEffect { setBars(identity) }
    val back: () -> Unit = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
    fun open(page: String, id: String? = null) {
        val target = if (id == null) page else "$page?id=${Uri.encode(id)}"
        nav.navigate(target) {
            launchSingleTop = true
            if (page in tabs) popUpTo("pending")
        }
    }
    // 新建回执只供首次进入详情使用。旋转、支付返回时按编号重新读取。
    var receipt by remember { mutableStateOf<SendOrder?>(null) }
    val background = if (identity) Coral else Paper
    Column(Modifier.fillMaxSize().background(background).statusBarsPadding()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .background(if (route in tabs) Color.White else background).navigationBarsPadding()
        .imePadding().background(background)) {
        NavHost(nav, "pending", Modifier.weight(1f).fillMaxWidth()) {
            composable("pending") {
                Pending(network, logout, { open(it) }, { open("parcel", it) })
            }
            composable("identity") { Identity(network, logout, back) { open("parcel", it) } }
            composable("parcel?id={id}") {
                ParcelDetail(network, it.arguments?.getString("id"), logout, back,
                    { id -> open("feedback", id) }, { id -> open("parcel", id) })
            }
            composable("feedback?id={id}") {
                FeedbackScreen(network, it.arguments?.getString("id"), logout, back)
            }
            composable("history") { History(network, logout, back) }
            composable("send") {
                SendHome(network, logout, { open("create-order") }, { open("order", it) },
                    { open("payment", it) }, { open(it) })
            }
            composable("create-order") {
                CreateOrder(network, logout, back) { order ->
                    receipt = order
                    nav.navigate("order?id=${Uri.encode(order.orderId)}") {
                        popUpTo("create-order") { inclusive = true }
                    }
                }
            }
            composable("order?id={id}") { destination ->
                val order = remember { receipt }
                LaunchedEffect(Unit) { receipt = null }
                OrderDetail(network, requireNotNull(destination.arguments?.getString("id")), order,
                    logout, back, { open("payment", it) }, { open("tracking", it) },
                    { nav.navigate("create-order") { popUpTo("send") } })
            }
            composable("payment?id={id}") {
                Payment(network, it.arguments?.getString("id"), back, logout)
            }
            composable("tracking?id={id}") {
                Tracking(network, it.arguments?.getString("id"), back, logout)
            }
            composable("profile") { Profile(network, logout) { open(it) } }
            composable("notices") { Notices(network, logout, back) }
        }
        if (route in tabs) {
            HorizontalDivider(color = Line)
            Row(Modifier.fillMaxWidth().background(Color.White.copy(alpha = .94f)).padding(horizontal = 24.dp)) {
                tabs.forEach { (key, tab) ->
                    val selected = key == route
                    Column(Modifier.weight(1f).selectable(selected, role = Role.Tab) {
                        if (!selected) open(key)
                    }.padding(vertical = 11.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Glyph(tab.second, if (selected) DeepCoral else Hint, 24.dp, selected)
                        Text(tab.first, color = if (selected) Ink else Hint, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
