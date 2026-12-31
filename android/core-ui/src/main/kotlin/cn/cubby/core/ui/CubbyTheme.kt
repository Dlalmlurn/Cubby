package cn.cubby.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Paper = Color(0xFFF6F3EE)
val Ink = Color(0xFF221E1B)
val Secondary = Color(0xFF6E665F)
val Hint = Color(0xFFABA39B)
val Line = Color(0xFFEEE9E2)
val Coral = Color(0xFFF0653B)
val DeepCoral = Color(0xFFD4512A)
val SoftCoral = Color(0xFFFDE9DF)

enum class Tone(val text: Color, val fill: Color) {
    Brand(DeepCoral, SoftCoral),
    Sun(Color(0xFF9A6A00), Color(0xFFFFF1C9)),
    Sky(Color(0xFF2F6CD0), Color(0xFFE4EDFB)),
    Rose(Color(0xFFC93C4B), Color(0xFFFBE3E6)),
    Leaf(Color(0xFF23865A), Color(0xFFE0F2E8)),
    Mute(Secondary, Color(0xFFF1EDE7)),
}

private val colors = lightColorScheme(
    primary = DeepCoral, onPrimary = Color.White,
    primaryContainer = SoftCoral, onPrimaryContainer = DeepCoral,
    secondary = Secondary, secondaryContainer = Paper, onSecondaryContainer = Ink,
    background = Paper, onBackground = Ink, surface = Color.White, onSurface = Ink,
    surfaceContainer = Color.White, surfaceContainerLow = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
    surfaceVariant = Paper, onSurfaceVariant = Secondary, surfaceTint = Color.Transparent,
    outline = Hint, outlineVariant = Line, error = Tone.Rose.text,
    errorContainer = Tone.Rose.fill, onErrorContainer = Tone.Rose.text,
)

@Composable
fun CubbyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
