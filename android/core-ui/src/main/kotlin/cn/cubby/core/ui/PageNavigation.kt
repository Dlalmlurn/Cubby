package cn.cubby.core.ui

import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

data class Page(val route: String, val title: String)

@Composable
fun PageNavigation(
    appTitle: String, pages: List<Page>, kiosk: Boolean = false,
    content: Map<String, @Composable () -> Unit> = emptyMap(),
) {
    val view = LocalView.current
    val window = remember(view) {
        generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.window
    }
    val light = MaterialTheme.colorScheme.background.luminance() > .5f
    SideEffect {
        if (window != null) {
            val bars = WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = light
            bars.isAppearanceLightNavigationBars = light
        }
    }
    val nav = rememberNavController()
    Scaffold { insets ->
        NavHost(nav, pages.first().route, Modifier.padding(insets)) {
            pages.forEachIndexed { index, page ->
                composable(page.route) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(appTitle, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.weight(1f))
                            if (kiosk) {
                                Text("第 ${index + 1} 步 / ${pages.size}")
                            } else {
                                var expanded by remember { mutableStateOf(false) }
                                Box {
                                    TextButton(onClick = { expanded = true }) { Text("全部页面") }
                                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                                        pages.forEach { item ->
                                            DropdownMenuItem(text = { Text(item.title) }, onClick = {
                                                expanded = false
                                                nav.navigate(item.route) { launchSingleTop = true }
                                            })
                                        }
                                    }
                                }
                            }
                        }
                        val screen = content[page.route]
                        if (screen != null) {
                            screen()
                            return@Column
                        }
                        Spacer(Modifier.weight(1f))
                        Text(page.title, style = MaterialTheme.typography.headlineLarge)
                        Spacer(Modifier.weight(1f))
                        val next = pages.getOrNull(index + 1)
                        Button(onClick = {
                            if (next == null) nav.popBackStack(pages.first().route, false)
                            else nav.navigate(next.route) { launchSingleTop = true }
                        }) {
                            Text(if (next == null) "返回起点" else "下一页 · ${next.title}")
                        }
                    }
                }
            }
        }
    }
}
