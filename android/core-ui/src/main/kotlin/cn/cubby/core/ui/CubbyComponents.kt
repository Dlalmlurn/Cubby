package cn.cubby.core.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// 学生端原型的 24 × 24 线性图标。
enum class Mark(val path: String) {
    Pin("M12 21s-7-6.2-7-11.5a7 7 0 0 1 14 0C19 14.8 12 21 12 21ZM9.5 9.5a2.5 2.5 0 1 1 5 0a2.5 2.5 0 1 1-5 0"),
    Bell("M6 8a6 6 0 1 1 12 0c0 7 3 8 3 8H3s3-1 3-8M10 20a2 2 0 0 0 4 0"),
    Code("M3 7V5a2 2 0 0 1 2-2h2M17 3h2a2 2 0 0 1 2 2v2M21 17v2a2 2 0 0 1-2 2h-2M7 21H5a2 2 0 0 1-2-2v-2M7.5 8v8M10.5 8v8M13.5 8v8M16.5 8v8"),
    Back("M20 12H4M11 5l-7 7 7 7"),
    Next("m9 5 7 7-7 7"),
    Down("m6 9 6 6 6-6"),
    Box("M21 8 12 3 3 8v8l9 5 9-5V8ZM3 8l9 5 9-5M12 13v8"),
    Send("M4 12 20 4l-4 16-4-7-8-1ZM12 13l8-9"),
    User("M8 8.5a4 4 0 1 1 8 0a4 4 0 1 1-8 0M4.5 20.5c1.2-3.6 4-5.5 7.5-5.5s6.3 1.9 7.5 5.5"),
    Refresh("M20 11a8 8 0 1 0-2.3 5.7M20 4v7h-7"),
    Plus("M12 5v14M5 12h14"),
    Arrow("M5 12h14M13 6l6 6-6 6"),
    Book("M5 4h11a3 3 0 0 1 3 3v13H8a3 3 0 0 1-3-3V4ZM5 17a3 3 0 0 1 3-3h11M9 8h6"),
    Alert("M3 12a9 9 0 1 1 18 0a9 9 0 1 1-18 0M12 7.5v5.5M12 16.5v.01"),
    History("M3 12a9 9 0 1 0 3-6.7L3 8M3 3v5h5M12 7v5l3 2"),
    Phone("M9 2.5h6q3 0 3 3v13q0 3-3 3H9q-3 0-3-3v-13q0-3 3-3ZM11 18h2"),
    Wallet("M4 9V7a2 2 0 0 1 2-2h12v4M4 9h16v11H4ZM16 14.5h.01"),
    Chat("M20 12a8 8 0 0 1-11.7 7.1L4 20l1-4A8 8 0 1 1 20 12Z"),
    Exit("M10 4H4v16h6M10 12h11M16 7l5 5-5 5"),
    Photo("M3 5h18v14H3ZM3 16l5-5 4 4 3-3 6 6M15 9h.1"),
}

@Composable
fun Glyph(mark: Mark, color: Color = Ink, size: Dp = 20.dp, selected: Boolean = false) {
    val path = remember(mark) { PathParser().parsePathString(mark.path).toPath() }
    Canvas(Modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            if (selected) drawPath(path, SoftCoral)
            drawPath(path, color, style = Stroke(1.9f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
fun RoundAction(mark: Mark, label: String, enabled: Boolean = true, dot: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = label }) {
        Box(Modifier.size(40.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Glyph(mark, if (enabled) Ink else Hint)
            if (dot) Box(Modifier.offset(7.dp, (-7).dp).size(11.dp).background(Coral, CircleShape)
                .border(2.dp, Color.White, CircleShape))
        }
    }
}

@Composable
fun PageHeader(title: String, back: () -> Unit, light: Boolean = false, action: @Composable () -> Unit = {}) {
    val color = if (light) Color.White else Ink
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 54.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(back, Modifier.semantics { contentDescription = "返回" }) { Glyph(Mark.Back, color, 24.dp) }
        Text(title, Modifier.weight(1f), color, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { action() }
    }
}

@Composable
fun Panel(
    modifier: Modifier = Modifier, radius: Dp = 20.dp, padding: Dp = 16.dp,
    onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(radius)).background(Color.White)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(horizontal = padding), content = content)
}

@Composable
fun Footer(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White)) {
        HorizontalDivider(color = Line)
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            content = content)
    }
}

@Composable
fun Action(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    color: Color = Coral, small: Boolean = false, onClick: () -> Unit,
) {
    Button(onClick, modifier.heightIn(min = if (small) 36.dp else 50.dp), enabled,
        shape = RoundedCornerShape(if (small) 11.dp else 16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = color,
            contentColor = if (color == Paper) Ink else Color.White,
            disabledContainerColor = if (color == Coral) Coral.copy(alpha = .5f) else Line,
            disabledContentColor = if (color == Coral) Color.White else Secondary),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) {
        Text(text, fontSize = if (small) 13.sp else 15.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
fun Pill(text: String, tone: Tone = Tone.Brand) {
    Text(text, Modifier.background(tone.fill, CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
        tone.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
}

@Composable
fun Choice(text: String, selected: Boolean, enabled: Boolean = true, compact: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.clip(shape).background(if (selected) SoftCoral else Color.White)
        .border(if (selected) 1.5.dp else 1.dp, if (selected) Coral else Line, shape)
        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 40.dp).padding(horizontal = if (compact) 9.dp else 13.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (selected) DeepCoral else Ink, fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
fun RadioMark(selected: Boolean) {
    Box(Modifier.size(20.dp).border(if (selected) 6.dp else 1.5.dp,
        if (selected) Coral else Color(0xFFD6CFC7), CircleShape))
}

@Composable
fun Caption(text: String, modifier: Modifier = Modifier, color: Color = Secondary) {
    Text(text, modifier, color, fontSize = 13.sp, lineHeight = 19.sp)
}

@Composable
fun Label(text: String) {
    Caption(text, Modifier.padding(start = 4.dp, top = 18.dp, bottom = 9.dp))
}

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun DetailRow(label: String, value: String, color: Color = Ink, divider: Boolean = true) {
    if (divider) HorizontalDivider(color = Line)
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Secondary, fontSize = 14.sp)
        Text(value, Modifier.weight(1f).padding(start = 12.dp), color, fontSize = 14.sp, textAlign = TextAlign.End)
    }
}

@Composable
fun CarrierLogo(name: String, small: Boolean = false, stacked: Boolean = false) {
    val label = if (name.uppercase().startsWith("EMS")) "EMS" else name.take(2)
    val color = when (label) {
        "中通" -> Color(0xFF2D6FD6)
        "圆通" -> Color(0xFF7B4BC4)
        "京东" -> Color(0xFFD8423A)
        "顺丰" -> Color(0xFF2B2724)
        "韵达" -> Color(0xFFE3A008)
        "申通" -> Color(0xFFE86A24)
        "极兔" -> Color(0xFFD9383A)
        "EMS" -> Tone.Leaf.text
        else -> Secondary
    }
    val size = if (stacked) 32 else if (small) 34 else 40
    val shape = if (stacked) CircleShape else RoundedCornerShape(if (small) 10.dp else 12.dp)
    Box(Modifier.size(size.dp).background(color, shape)
        .then(if (stacked) Modifier.border(2.dp, Ink, shape) else Modifier), contentAlignment = Alignment.Center) {
        Text(label.ifBlank { "件" }, color = Color.White, fontWeight = FontWeight.Bold,
            fontSize = if (stacked) 11.sp else if (small) 13.sp else 15.sp, maxLines = 1)
    }
}
