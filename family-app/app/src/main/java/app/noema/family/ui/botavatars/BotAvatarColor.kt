package app.noema.family.ui.botavatars

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

/**
 * Port of BotAvatarsKit's `BotColor` (sRGB 0..255 with HSL shade/mix fidelity).
 * Tuned with NOEMA's warm ink defaults (`#14110F` and `#FFF8EE`).
 */
data class BotColor(
    val r: Double,
    val g: Double,
    val b: Double,
    internal val hsl: Hsl? = null,
) {
    internal data class Hsl(val h: Double, val s: Double, val l: Double)

    val composeColor: Color
        get() = Color(
            red = (r / 255.0).coerceIn(0.0, 1.0).toFloat(),
            green = (g / 255.0).coerceIn(0.0, 1.0).toFloat(),
            blue = (b / 255.0).coerceIn(0.0, 1.0).toFloat(),
            alpha = 1f,
        )

    fun toArgb(alpha: Double = 1.0): Int {
        val a = (alpha.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt().coerceIn(0, 255)
        val ri = (r + 0.5).toInt().coerceIn(0, 255)
        val gi = (g + 0.5).toInt().coerceIn(0, 255)
        val bi = (b + 0.5).toInt().coerceIn(0, 255)
        return (a shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    /** Relative luminance (WCAG), 0..1. */
    val luminance: Double
        get() {
            fun lin(v: Double): Double {
                val x = v / 255.0
                return if (x <= 0.03928) x / 12.92 else ((x + 0.055) / 1.055).pow(2.4)
            }
            return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
        }

    /** Face ink for a body colour: warm dark ink, or warm cream ink on a dark body. */
    val autoInk: BotColor
        get() = if (luminance < 0.14) LightInk else DarkInk

    fun shade(dl: Double, ds: Double = 0.0): BotColor {
        val (h, s, l) = rgbToHsl(r, g, b)
        val ns = clamp01(s + ds + if (dl < 0) -dl * 0.25 else 0.0)
        val nl = clamp01(l + dl)
        return fromHsl(Hsl(tenth(h * 360.0), tenth(ns * 100.0), tenth(nl * 100.0)))
    }

    internal val hslNums: Hsl
        get() = hsl ?: shade(0.0).hsl!!

    fun mix(other: BotColor, t: Double): BotColor {
        val a = hslNums
        val b = other.hslNums
        return fromHsl(
            Hsl(
                h = tenth(a.h + (b.h - a.h) * t),
                s = tenth(a.s + (b.s - a.s) * t),
                l = tenth(a.l + (b.l - a.l) * t),
            )
        )
    }

    internal val linear: DoubleArray
        get() {
            fun toLin(v: Double): Double = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            return doubleArrayOf(toLin(r / 255.0), toLin(g / 255.0), toLin(b / 255.0))
        }

    companion object {
        val DarkInk = fromHex("#14110F")
        val LightInk = fromHex("#FFF8EE")

        internal fun fromHsl(hsl: Hsl): BotColor {
            val (r, g, b) = hslToRgb(hsl.h / 360.0, hsl.s / 100.0, hsl.l / 100.0)
            return BotColor(r, g, b, hsl)
        }

        fun fromCompose(c: Color): BotColor =
            BotColor(c.red * 255.0, c.green * 255.0, c.blue * 255.0)

        fun fromHex(hex: String): BotColor {
            var h = hex.trim().removePrefix("#")
            if (h.length == 3) h = "${h[0]}${h[0]}${h[1]}${h[1]}${h[2]}${h[2]}"
            val n = h.toIntOrNull(16) ?: 0x808080
            return BotColor(((n shr 16) and 255).toDouble(), ((n shr 8) and 255).toDouble(), (n and 255).toDouble())
        }
    }
}

private fun tenth(v: Double): Double = round(v * 10.0) / 10.0
private fun clamp01(v: Double): Double = min(1.0, max(0.0, v))

internal fun rgbToHsl(r0: Double, g0: Double, b0: Double): Triple<Double, Double, Double> {
    val r = r0 / 255.0
    val g = g0 / 255.0
    val b = b0 / 255.0
    val mx = max(r, max(g, b))
    val mn = min(r, min(g, b))
    val l = (mx + mn) / 2.0
    if (abs(mx - mn) < 1e-12) return Triple(0.0, 0.0, l)
    val d = mx - mn
    val s = if (l > 0.5) d / (2.0 - mx - mn) else d / (mx + mn)
    val h = when (mx) {
        r -> (g - b) / d + if (g < b) 6.0 else 0.0
        g -> (b - r) / d + 2.0
        else -> (r - g) / d + 4.0
    }
    return Triple(h / 6.0, s, l)
}

internal fun hslToRgb(h: Double, s: Double, l: Double): Triple<Double, Double, Double> {
    if (s == 0.0) return Triple(l * 255.0, l * 255.0, l * 255.0)
    val q = if (l < 0.5) l * (1.0 + s) else l + s - l * s
    val p = 2.0 * l - q
    fun f(t0: Double): Double {
        val t = ((t0 % 1.0) + 1.0) % 1.0
        return when {
            t < 1.0 / 6.0 -> p + (q - p) * 6.0 * t
            t < 0.5 -> q
            t < 2.0 / 3.0 -> p + (q - p) * (2.0 / 3.0 - t) * 6.0
            else -> p
        }
    }
    return Triple(f(h + 1.0 / 3.0) * 255.0, f(h) * 255.0, f(h - 1.0 / 3.0) * 255.0)
}
