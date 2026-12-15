package app.noema.family.ui.botavatars

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.noema.family.ui.Ink
import app.noema.family.ui.Paper
import app.noema.family.ui.Peach
import kotlinx.coroutines.delay

/** Puts the bubble under (or over) the mascot, centred on it, and always fully on screen. */
private class BubblePosition(private val below: Boolean, private val gap: Int, private val margin: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2)
            .coerceIn(margin, (windowSize.width - popupContentSize.width - margin).coerceAtLeast(margin))
        val under = anchorBounds.bottom + gap
        val over = anchorBounds.top - gap - popupContentSize.height
        val fitsUnder = under + popupContentSize.height <= windowSize.height - margin
        val y = if ((below && fitsUnder) || over < margin) under else over
        return IntOffset(x, y)
    }
}

/**
 * Minimal, playful NOEMA mascot wrapper around [BotAvatar].
 *
 * Tapping makes the mascot hop & spin and shows a compact warm speech-bubble popup
 * with a short contextual message (cycling through [messages] on repeated taps)
 * that auto-dismisses cleanly without cluttering the screen.
 */
@Composable
fun NoemaMascot(
    type: BotAvatarType,
    messages: List<String>,
    modifier: Modifier = Modifier,
    state: BotAvatarState = BotAvatarState.DEFAULT,
    size: Dp = 36.dp,
    color: Color? = null,
    face: BotAvatarFace? = BotAvatarFace.EYES,
    paused: Boolean = false,
    popupBelow: Boolean = true,
    onTapExtra: (() -> Unit)? = null,
) {
    var showPopup by remember { mutableStateOf(false) }
    var tapCount by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current

    LaunchedEffect(showPopup, tapCount) {
        if (showPopup) {
            delay(3600)
            showPopup = false
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        BotAvatar(
            type = type,
            state = state,
            size = size,
            color = color,
            face = face,
            paused = paused,
            interactive = true,
            onTap = {
                if (messages.isNotEmpty()) {
                    tapCount++
                    showPopup = true
                }
                onTapExtra?.invoke()
            },
        )

        if (showPopup && messages.isNotEmpty()) {
            val text = messages[(tapCount - 1).coerceAtLeast(0) % messages.size]
            val gap = with(density) { 6.dp.roundToPx() }
            val margin = with(density) { 12.dp.roundToPx() }
            Popup(
                popupPositionProvider = remember(popupBelow, gap, margin) { BubblePosition(popupBelow, gap, margin) },
                onDismissRequest = { showPopup = false },
                properties = PopupProperties(focusable = false),
            ) {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn() + scaleIn(initialScale = 0.88f),
                    exit = fadeOut() + scaleOut(targetScale = 0.9f),
                ) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = Paper,
                        contentColor = Ink,
                        shadowElevation = 6.dp,
                        border = BorderStroke(1.dp, Peach),
                        modifier = Modifier.widthIn(min = 120.dp, max = 230.dp),
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = Ink,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }
    }
}
