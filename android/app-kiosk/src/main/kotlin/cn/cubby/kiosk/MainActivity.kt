package cn.cubby.kiosk

import android.app.Application
import android.os.Bundle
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
    Page("pickup", "扫取件码"),
    Page("photo", "拍照"),
    Page("identity", "扫身份码并提交"),
    Page("result", "结果"),
)

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CubbyTheme { PageNavigation("Cubby · 自助出库机", pages, kiosk = true) }
        }
    }
}
