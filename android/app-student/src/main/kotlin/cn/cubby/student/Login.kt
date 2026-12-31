package cn.cubby.student

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.cubby.core.network.ApiFailure
import cn.cubby.core.network.CubbyNetwork
import cn.cubby.core.ui.*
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

    Column(Modifier.fillMaxSize().background(Paper).safeDrawingPadding().imePadding()
        .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Spacer(Modifier.height(40.dp))
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(50.dp).background(Coral, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center) { Glyph(Mark.Box, Color.White, 32.dp) }
            Text("Cubby", fontWeight = FontWeight.Black, fontSize = 32.sp, color = Ink)
            Pill("学生端")
        }
        Spacer(Modifier.height(10.dp))
        Text(if (register) "注册账户" else "手机号登录", color = Ink, fontWeight = FontWeight.Bold, fontSize = 26.sp)
        Panel(padding = 6.dp) {
            val colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent,
                focusedBorderColor = SoftCoral, disabledBorderColor = Color.Transparent)
            OutlinedTextField(mobile, { mobile = it }, Modifier.fillMaxWidth(), enabled = !busy,
                colors = colors, shape = RoundedCornerShape(14.dp), label = { Text("手机号") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
            HorizontalDivider(Modifier.padding(horizontal = 14.dp))
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
                colors = colors, shape = RoundedCornerShape(14.dp), enabled = !busy,
                label = { Text("六位验证码") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                trailingIcon = { TextButton({ submit(true) }, enabled = !busy && mobile.isNotBlank()) { Text("获取验证码") } })
        }
        if (status.isNotBlank()) Caption(status, color = if (status == "验证码已发送") Tone.Leaf.text else Tone.Rose.text)
        Action(if (register) "注册并登录" else "登录", Modifier.fillMaxWidth(),
            !busy && code.length == 6 && mobile.isNotBlank()) { submit(false) }
        TextButton({ register = !register; code = ""; status = "" }, Modifier.align(Alignment.CenterHorizontally),
            enabled = !busy) { Text(if (register) "已有账户，去登录" else "首次使用，去注册") }
    }
}
