package app.noema.family.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * NOEMA design tokens (Material 3 Expressive).
 * Brand: warm orange on cream, deep ink text. Text colours meet WCAG AA (most AAA) on their surfaces.
 * Status colours carry meaning everywhere: calm (green), sleep (indigo), watch (amber), urgent (orange), emergency (red).
 */
val Ink = Color(0xFF14110F)          // primary text, 17:1 on Cream
val Cream = Color(0xFFFFF8EE)        // background
val Orange = Color(0xFFF28C28)       // brand: fills and accents (with Ink text on it)
val OrangeText = Color(0xFF8A4300)   // orange for text on Cream, 7.1:1
val Muted = Color(0xFF4A4038)        // secondary text, 9.6:1 on Cream
val Paper = Color(0xFFFFFFFF)
val Danger = Color(0xFFB3261E)       // emergencies, 6.5:1 on white
val Ok = Color(0xFF1E6B34)           // good / online, 6.7:1 on white
val Warn = Color(0xFF7A5900)         // watch-level, 6.2:1 on white

// Expressive surfaces and state colours
val Peach = Color(0xFFFFE6CC)        // primary container
val Sand = Color(0xFFF6EADB)         // surface container
val SandHi = Color(0xFFEFDFCB)       // surface container high
val SleepIndigo = Color(0xFF3F4A9E)  // asleep
val SleepContainer = Color(0xFFDDE1FF)
val CalmGreen = Color(0xFF2E7D4F)
val CalmContainer = Color(0xFFCFF0DA)
val CryContainer = Color(0xFFFFD7C2)
val AlertContainer = Color(0xFFFFDAD6)

private val scheme = lightColorScheme(
    primary = Orange, onPrimary = Ink,
    primaryContainer = Peach, onPrimaryContainer = Color(0xFF3A1D00),
    secondary = OrangeText, onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDDB8), onSecondaryContainer = Color(0xFF2C1600),
    tertiary = SleepIndigo, onTertiary = Color.White,
    tertiaryContainer = SleepContainer, onTertiaryContainer = Color(0xFF0E1A6B),
    background = Cream, onBackground = Ink,
    surface = Cream, onSurface = Ink, surfaceVariant = Color(0xFFF3E7D8), onSurfaceVariant = Muted,
    surfaceContainerLowest = Paper, surfaceContainerLow = Color(0xFFFFF2E2), surfaceContainer = Sand,
    surfaceContainerHigh = SandHi, surfaceContainerHighest = Color(0xFFE8D6C0),
    error = Danger, onError = Color.White, errorContainer = AlertContainer, onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF8C7B6B), outlineVariant = Color(0xFFD9C6B2),
)

/** Bolder, larger display styles for the numbers and states that judges should read from afar. */
private val type = Typography().run {
    copy(
        displayLarge = displayLarge.copy(fontWeight = FontWeight.Black),
        displayMedium = displayMedium.copy(fontWeight = FontWeight.Black),
        displaySmall = displaySmall.copy(fontWeight = FontWeight.ExtraBold),
        headlineLarge = headlineLarge.copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.Bold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.Bold),
    )
}

/** Big friendly containers: expressive shape scale. */
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp), extraLarge = RoundedCornerShape(36.dp),
)

val NumberStyle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Black, letterSpacing = (-0.5).sp)

/** App theme. [largeText] scales all text by 1.25 on top of the phone's own font size setting. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun NoemaTheme(largeText: Boolean, content: @Composable () -> Unit) {
    val d = LocalDensity.current
    val density = if (largeText) Density(d.density, d.fontScale * 1.25f) else d
    CompositionLocalProvider(LocalDensity provides density) {
        MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), shapes = shapes,
            typography = type, content = content)
    }
}

fun severityColor(severity: String?): Color = when (severity) {
    "emergency" -> Danger
    "urgent" -> OrangeText
    "watch" -> Warn
    else -> Muted
}

/** A soft container colour per severity, for alert cards. */
fun severityContainer(severity: String?): Color = when (severity) {
    "emergency" -> AlertContainer
    "urgent" -> CryContainer
    "watch" -> Color(0xFFFFEFC2)
    else -> Sand
}
