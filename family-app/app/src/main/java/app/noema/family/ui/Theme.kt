package app.noema.family.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

// NOEMA palette. Text colours meet WCAG AA (most AAA) on Cream.
val Ink = Color(0xFF14110F)          // primary text, 17:1 on Cream
val Cream = Color(0xFFFFF8EE)        // background
val Orange = Color(0xFFF28C28)       // brand: fills and accents only (with Ink text on it)
val OrangeText = Color(0xFF8A4300)   // orange for text on Cream, 7.1:1
val Muted = Color(0xFF4A4038)        // secondary text, 9.6:1 on Cream
val Paper = Color(0xFFFFFFFF)
val Danger = Color(0xFFB3261E)       // emergencies, 6.5:1 on white
val Ok = Color(0xFF1E6B34)           // good / online, 6.7:1 on white
val Warn = Color(0xFF7A5900)         // watch-level, 6.2:1 on white

private val scheme = lightColorScheme(
    primary = Orange, onPrimary = Ink,
    secondary = OrangeText, onSecondary = Color.White,
    background = Cream, onBackground = Ink,
    surface = Cream, onSurface = Ink, surfaceVariant = Color(0xFFF3E7D8), onSurfaceVariant = Muted,
    error = Danger, onError = Color.White,
    outline = Color(0xFF8C7B6B),
)

/** App theme. [largeText] scales all text by 1.25 on top of the phone's own font size setting. */
@Composable
fun NoemaTheme(largeText: Boolean, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val density = if (largeText) Density(d.density, d.fontScale * 1.25f) else d
    CompositionLocalProvider(LocalDensity provides density) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

fun severityColor(severity: String?): Color = when (severity) {
    "emergency" -> Danger
    "urgent" -> OrangeText
    "watch" -> Warn
    else -> Muted
}
