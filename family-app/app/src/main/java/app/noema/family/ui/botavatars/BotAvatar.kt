package app.noema.family.ui.botavatars

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.random.Random

/**
 * Animated 3D bot avatar ported from BotAvatarsKit (Jakubantalik/Libraries.dev) to Jetpack Compose.
 *
 * The layout box is exactly [size] square; its internal canvas overscans by 1.5x so hops and
 * 360° flips are never clipped. Tapping triggers a playful hop + spin (plus optional [onTap]).
 */
@Composable
fun BotAvatar(
    type: BotAvatarType = BotAvatarType.CLOVER,
    state: BotAvatarState = BotAvatarState.DEFAULT,
    modifier: Modifier = Modifier,
    face: BotAvatarFace? = null,
    size: Dp = 64.dp,
    color: Color? = null,
    ink: Color? = null,
    brightness: Double = 1.0,
    saturation: Double = 1.15,
    speed: Double = 1.0,
    paused: Boolean = false,
    seed: Double? = null,
    shading: BotAvatarShading = BotAvatarShading.PLASTIC,
    shadow: Double = 0.35,
    highlight: Double = 1.25,
    depth: Double = 0.65,
    light: Double = 265.0,
    rim: Double = 0.5,
    spread: Double = 1.55,
    interactive: Boolean = true,
    jump: BotAvatarJumpConfig = BotAvatarJumpConfig.Defaults,
    contentDescriptionText: String? = null,
    onTap: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val resolvedSeed = remember(seed) { seed ?: Random.nextDouble() }
    val sim = remember(resolvedSeed) { BotAvatarSim(resolvedSeed, state) }
    val renderState = remember { BotAvatarRenderState() }

    LaunchedEffect(state) { sim.setState(state) }
    LaunchedEffect(jump) { sim.setJump(jump) }

    val picked = remember(type, color) { color?.let { BotColor.fromCompose(it) } ?: type.paletteColor }
    val bodyColor = remember(picked, brightness, saturation) {
        if (brightness == 1.0 && saturation == 1.0) picked
        else picked.shade((brightness.coerceIn(0.0, 2.0) - 1.0) * 0.35, (saturation.coerceIn(0.0, 2.0) - 1.0) * 0.5)
    }
    val inkColor = remember(ink, bodyColor) { ink?.let { BotColor.fromCompose(it) } ?: bodyColor.autoInk }
    val scale = density.density.toDouble().coerceAtMost(2.0)
    val sizePx = with(density) { size.toPx().toDouble() }
    val frozen = paused || speed <= 0.0

    val cfg = remember(type, face, bodyColor, inkColor, shading, shadow, highlight, depth, light, rim, spread, scale, frozen) {
        BotAvatarDrawConfig.forType(type, face, bodyColor, inkColor).copy(
            shading = shading,
            shadow = shadow.coerceIn(0.0, 2.0),
            highlight = highlight.coerceIn(0.0, 2.0),
            depth = depth.coerceIn(0.2, 2.0),
            light = light,
            rim = rim.coerceIn(0.0, 2.0),
            spread = spread.coerceIn(0.4, 2.5),
            scale = scale,
            still = frozen,
        )
    }

    LaunchedEffect(type, sizePx, depth, shading, frozen) {
        if (shading == BotAvatarShading.PLASTIC && !frozen) {
            warmBotAvatarPlastic(type, devicePx = sizePx * scale, depth = depth)
        }
    }

    var frameTick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(frozen, speed) {
        if (frozen) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                if (lastNanos != 0L) {
                    val dt = ((now - lastNanos) / 1_000_000_000.0).coerceIn(0.0, 0.05)
                    sim.update(dt * speed)
                }
                lastNanos = now
                frameTick = now
            }
        }
    }

    val fullDp = size * BOT_AVATAR_OVERSCAN.toFloat()
    val riseOffset = -(size * BOT_AVATAR_RISE.toFloat())
    val a11y = contentDescriptionText ?: "${type.preset.label} mascot, ${state.label}"

    Box(
        modifier = modifier
            .size(size)
            .semantics {
                contentDescription = a11y
                role = Role.Image
            }
            .then(
                if (interactive || onTap != null) {
                    Modifier.pointerInput(interactive, paused, onTap) {
                        detectTapGestures(onTap = {
                            if (interactive && !paused) sim.poke()
                            onTap?.invoke()
                        })
                    }
                } else Modifier
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .requiredSize(fullDp)
                .offset(y = riseOffset),
        ) {
            // Read frameTick so Compose invalidates draw on each vsync frame
            @Suppress("UNUSED_EXPRESSION")
            frameTick
            val box = this.size.width / BOT_AVATAR_OVERSCAN
            val pose = if (frozen) BotAvatarPose.rest(state) else sim.pose
            drawIntoCanvas { c ->
                drawBotAvatarFrame(c.nativeCanvas, box, pose, cfg, renderState)
            }
        }
    }
}
