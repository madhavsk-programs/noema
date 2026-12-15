package app.noema.family.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import app.noema.family.ui.CalmGreen
import app.noema.family.ui.Muted
import app.noema.family.ui.Orange
import app.noema.family.ui.SleepIndigo

/*
 * Small expressive building blocks shared by the home, nanny and health screens.
 * Experimental Material 3 Expressive APIs (MaterialShapes, wavy progress) are used only here and in the
 * screens that call these, so they are easy to swap if they change.
 */

/** The baby's state as a shape: asleep = soft 12-sided cookie, awake = sunny, crying = burst. */
data class StateLook(val polygon: RoundedPolygon, val color: Color, val container: Color)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun stateLook(state: String?): StateLook = when (state) {
    "asleep" -> StateLook(MaterialShapes.Cookie12Sided, SleepIndigo, Color(0xFFDDE1FF))
    "crying" -> StateLook(MaterialShapes.SoftBurst, Color(0xFFC2410C), Color(0xFFFFD7C2))
    "awake", "stirring" -> StateLook(MaterialShapes.Sunny, Orange, Color(0xFFFFE6CC))
    else -> StateLook(MaterialShapes.Cookie9Sided, Muted, Color(0xFFF3E7D8))
}

/** A Material shape that morphs (with the theme's expressive spring) into the next one when it changes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MorphingShape(target: RoundedPolygon, color: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit = {}) {
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val progress = remember { Animatable(1f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(target) {
        if (target === to) return@LaunchedEffect
        from = to
        to = target
        progress.snapTo(0f)
        progress.animateTo(1f, spec)
    }
    val morph = remember(from, to) { Morph(from, to) }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val path = morph.toPath(progress.value)  // MaterialShapes are normalised to a 1x1 box
            scale(size.width, size.height, pivot = Offset.Zero) { drawPath(path, color) }
        }
        content()
    }
}

/** A wavy progress ring with a big number in the middle and a label under it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StatRing(value: String, label: String, progress: Float, color: Color, modifier: Modifier = Modifier, size: Dp = 76.dp) {
    Column(modifier.semantics(mergeDescendants = true) { contentDescription = "$label $value" },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            CircularWavyProgressIndicator(progress = { progress.coerceIn(0.03f, 1f) }, modifier = Modifier.fillMaxSize(),
                color = color, trackColor = color.copy(alpha = 0.16f))
            Text(value, fontSize = 20.sp, fontWeight = FontWeight.Black)
        }
        Text(label, style = MaterialTheme.typography.labelLarge, color = Muted)
    }
}

val RingColors = mapOf("sleep" to SleepIndigo, "feeds" to Orange, "diapers" to Color(0xFF1F7A8C), "meds" to CalmGreen)
