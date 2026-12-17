package cn.cubby.student

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import kotlinx.coroutines.launch

@Composable
internal fun Login(network: CubbyNetwork, onSuccess: () -> Unit) {
    var mobile by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit(send: Boolean) {
        busy = true
        status = ""
        scope.launch {
            try {
                if (send) {
                    network.sendCode(mobile, register)
                    status = "验证码已发送"
                } else {
                    network.login(mobile, code, register)
                    onSuccess()
                }
            } catch (error: ApiFailure) {
                status = error.message.orEmpty()
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
        .padding(28.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Spacer(Modifier.height(44.dp))
        Text("Cubby · 学生端", color = MaterialTheme.colorScheme.primary)
        Text(if (register) "注册账户" else "手机号登录", style = MaterialTheme.typography.headlineLarge)
        OutlinedTextField(mobile, { mobile = it }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text("手机号") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
            enabled = !busy, label = { Text("六位验证码") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            trailingIcon = { TextButton({ submit(true) }, enabled = !busy && mobile.isNotBlank()) { Text("获取验证码") } })
        if (status.isNotBlank()) Text(status)
        Button({ submit(false) }, Modifier.fillMaxWidth(), enabled = !busy && code.length == 6 && mobile.isNotBlank()) {
            Text(if (register) "注册并登录" else "登录")
        }
        TextButton({ register = !register; code = ""; status = "" }, enabled = !busy) {
            Text(if (register) "已有账户，去登录" else "首次使用，去注册")
        }
    }
}
