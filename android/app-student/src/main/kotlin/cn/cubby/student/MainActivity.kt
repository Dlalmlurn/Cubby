package cn.cubby.student

import android.app.Application
import android.os.Bundle
import androidx.compose.runtime.*
import cn.cubby.core.network.CubbyNetwork
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import cn.cubby.core.ui.CubbyTheme
import cn.cubby.core.ui.Page
import cn.cubby.core.ui.PageNavigation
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
        setContent {
            CubbyTheme {
                var signedIn by remember { mutableStateOf(network.hasSession()) }
                if (signedIn) PageNavigation("Cubby · 学生端", pages.drop(1), content = mapOf(
                    "feedback" to { cn.cubby.student.exception.FeedbackScreen(network) { network.logout(); signedIn = false } },
                    "pending" to { Pending(network) { network.logout(); signedIn = false } },
                    "payment" to { cn.cubby.student.sendhandle.Payment(network) { signedIn = false } },
                    "tracking" to { cn.cubby.student.sendhandle.Tracking(network) { signedIn = false } },
                    "send" to { cn.cubby.student.sendorder.SendHome(network) { network.logout(); signedIn = false } },
                    "create-order" to { cn.cubby.student.sendorder.CreateOrder(network) { network.logout(); signedIn = false } },
                    "order" to { cn.cubby.student.sendorder.OrderDetail(network) { network.logout(); signedIn = false } },
                    "identity" to { cn.cubby.student.account.Identity(network) { network.logout(); signedIn = false } },
                    "profile" to { cn.cubby.student.account.Profile(network) { network.logout(); signedIn = false } },
                    "notices" to { cn.cubby.student.account.Notices(network) { network.logout(); signedIn = false } },
                    "history" to { cn.cubby.student.pickup.History(network) { network.logout(); signedIn = false } },
                    "parcel" to { cn.cubby.student.returns.ParcelDetail(network) { network.logout(); signedIn = false } },
                ))
                else Login(network) { signedIn = true }
            }
        }
    }
}
