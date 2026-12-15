package app.noema.family.ui.botavatars

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.SweepGradient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Glossy toy-plastic material ported from BotAvatarsKit's `BotAvatarPlastic.swift`:
 * Felzenszwalb-Huttenlocher EDT + multigrid Poisson torsion height-field + horizon AO +
 * 64x64 specular/Fresnel/window matcap + SweepGradient side stack + BitmapShader front cap.
 */

internal const val BOT_AVATAR_PAD = 3.0
internal const val BOT_AVATAR_SPAN = 100.0 + 2.0 * BOT_AVATAR_PAD
private const val PAD = BOT_AVATAR_PAD
private const val SPAN = BOT_AVATAR_SPAN
private const val M = 64
private const val MM = M * M
private const val CONIC_STOPS = 24
private const val INF = 1e12f
private const val EL = 48.0 * PI / 180.0
private val E_XY = cos(EL)
private val E_Z = sin(EL)
internal const val PLASTIC_SLICES = 17
private const val BIN = 1.0 / 48.0

internal fun pillowProfile(z: Double, cap: Double): Double =
    cap + (1.0 - cap) * sqrt(max(0.0, 1.0 - z * z))

internal class BotAvatarForm(
    val n: Int,
    val i00: IntArray,
    val wx: IntArray,
    val wy: IntArray,
    val ao: IntArray,
)

private fun edt1d(f: FloatArray, n: Int, d: FloatArray, s: IntArray, v: IntArray, z: FloatArray) {
    var k = 0
    v[0] = 0
    z[0] = -1e30f
    z[1] = 1e30f
    for (q in 1 until n) {
        var x: Float
        while (true) {
            val vk = v[k]
            val fq = q.toFloat()
            val fvk = vk.toFloat()
            x = (f[q] + fq * fq - f[vk] - fvk * fvk) / (2f * (fq - fvk))
            if (x > z[k]) break
            k--
        }
        k++
        v[k] = q
        z[k] = x
        z[k + 1] = 1e30f
    }
    k = 0
    for (q in 0 until n) {
        while (z[k + 1] < q.toFloat()) k++
        val vk = v[k]
        val dq = (q - vk).toFloat()
        d[q] = dq * dq + f[vk]
        s[q] = vk
    }
}

private fun edt2d(mask: ByteArray, site: Byte, n: Int, out: FloatArray, near: IntArray?, wantNear: Boolean) {
    val f = FloatArray(n)
    val d = FloatArray(n)
    val s = IntArray(n)
    val v = IntArray(n)
    val z = FloatArray(n + 1)
    val g = FloatArray(n * n)
    val row = IntArray(n * n)
    for (x in 0 until n) {
        for (y in 0 until n) f[y] = if (mask[y * n + x] == site) 0f else INF
        edt1d(f, n, d, s, v, z)
        for (y in 0 until n) {
            g[y * n + x] = d[y]
            row[y * n + x] = s[y]
        }
    }
    for (y in 0 until n) {
        val o = y * n
        for (x in 0 until n) f[x] = g[o + x]
        edt1d(f, n, d, s, v, z)
        for (x in 0 until n) {
            out[o + x] = d[x]
            if (wantNear && near != null) near[o + x] = row[o + s[x]] * n + s[x]
        }
    }
}

private fun blur5(a: FloatArray, n: Int, tmp: FloatArray) {
    for (y in 0 until n) {
        val o = y * n
        for (x in 0 until n) {
            val x0 = if (x < 2) 0 else x - 2
            val x1 = if (x < 1) 0 else x - 1
            val x3 = if (x > n - 2) n - 1 else x + 1
            val x4 = if (x > n - 3) n - 1 else x + 2
            tmp[o + x] = (a[o + x0] + 4f * a[o + x1] + 6f * a[o + x] + 4f * a[o + x3] + a[o + x4]) * 0.0625f
        }
    }
    for (x in 0 until n) {
        for (y in 0 until n) {
            val y0 = if (y < 2) 0 else y - 2
            val y1 = if (y < 1) 0 else y - 1
            val y3 = if (y > n - 2) n - 1 else y + 1
            val y4 = if (y > n - 3) n - 1 else y + 2
            a[y * n + x] = (tmp[y0 * n + x] + 4f * tmp[y1 * n + x] + 6f * tmp[y * n + x] + 4f * tmp[y3 * n + x] + tmp[y4 * n + x]) * 0.0625f
        }
    }
}

private fun poisson(cov: IntArray, n0: Int, u: Float): FloatArray {
    class Level(val n: Int, val mask: ByteArray, val phi: FloatArray)
    val levels = ArrayList<Level>()
    var n = n0
    var f = 1
    while ((f <= 4 && n % 2 == 0) || f == 1) {
        val mask = ByteArray(n * n)
        for (y in 0 until n) {
            for (x in 0 until n) {
                var sum = 0
                for (j in 0 until f) {
                    for (i in 0 until f) sum += cov[(y * f + j) * n0 + x * f + i]
                }
                mask[y * n + x] = if (sum >= 128 * f * f) 1 else 0
            }
        }
        levels.add(Level(n, mask, FloatArray(n * n)))
        if (f == 4) break
        n = n shr 1
        f = f shl 1
    }

    fun sweep(l: Level, s: Float, iters: Int, om: Float) {
        val ln = l.n
        val s2 = s * s
        val phi = l.phi
        val mask = l.mask
        for (it in 0 until iters) {
            for (y in 1 until ln - 1) {
                val o = y * ln
                for (x in 1 until ln - 1) {
                    val i = o + x
                    if (mask[i].toInt() == 0) continue
                    val v = (phi[i - 1] + phi[i + 1] + phi[i - ln] + phi[i + ln] + s2) * 0.25f
                    phi[i] += om * (v - phi[i])
                }
            }
        }
    }

    for (l in levels.size - 1 downTo 0) {
        val lf = (1 shl l).toFloat()
        if (l < levels.size - 1) {
            val c = levels[l + 1]
            val ln = levels[l].n
            val cn = c.n
            for (y in 0 until ln) {
                val fy = ((y + 0.5f) / 2f - 0.5f).coerceIn(0f, (cn - 1).toFloat())
                val y0 = fy.toInt()
                val y1 = min(cn - 1, y0 + 1)
                val ty = fy - y0
                for (x in 0 until ln) {
                    val i = y * ln + x
                    if (levels[l].mask[i].toInt() == 0) continue
                    val fx = ((x + 0.5f) / 2f - 0.5f).coerceIn(0f, (cn - 1).toFloat())
                    val x0 = fx.toInt()
                    val x1 = min(cn - 1, x0 + 1)
                    val tx = fx - x0
                    levels[l].phi[i] = (c.phi[y0 * cn + x0] * (1f - tx) + c.phi[y0 * cn + x1] * tx) * (1f - ty) +
                        (c.phi[y1 * cn + x0] * (1f - tx) + c.phi[y1 * cn + x1] * tx) * ty
                }
            }
        }
        val om = min(1.9f, 2f / (1f + sin(PI / levels[l].n).toFloat()) - 0.05f)
        sweep(levels[l], u * lf, 4, 1f)
        sweep(levels[l], u * lf, if (l == 2) 100 else if (l == 1) 30 else 16, om)
        sweep(levels[l], u * lf, 8, 1f)
    }
    return levels[0].phi
}

private val DX = intArrayOf(1, 1, 0, -1, -1, -1, 0, 1)
private val DY = intArrayOf(0, 1, 1, 1, 0, -1, -1, -1)
private val DL = floatArrayOf(1f, sqrt(2f), 1f, sqrt(2f), 1f, sqrt(2f), 1f, sqrt(2f))

private fun bakeBotAvatarForm(cov: IntArray, n: Int, halfDepth: Double): BotAvatarForm {
    val u = (SPAN / n).toFloat()
    val nn = n * n
    val mask = ByteArray(nn) { if (cov[it] >= 128) 1 else 0 }

    val dIn = FloatArray(nn)
    val dOut = FloatArray(nn)
    val nearIn = IntArray(nn)
    edt2d(mask, 0, n, dIn, null, wantNear = false)
    edt2d(mask, 1, n, dOut, nearIn, wantNear = true)

    val sd = FloatArray(nn)
    val tmp = FloatArray(nn)
    for (i in 0 until nn) {
        val a = cov[i] / 255f
        sd[i] = u * when {
            a > 0f && a < 1f -> a - 0.5f
            mask[i].toInt() != 0 -> sqrt(dIn[i]) - 0.5f
            else -> 0.5f - sqrt(dOut[i])
        }
    }
    blur5(sd, n, tmp)
    blur5(sd, n, tmp)

    val phi = poisson(cov, n, u)
    var phiMax = 0f
    for (i in 0 until nn) if (phi[i] > phiMax) phiMax = phi[i]
    val rIn = 2f * sqrt(phiMax)
    val hMax = min(0.9f * halfDepth.toFloat() + 0.12f * rIn, 1.2f * rIn)
    val kh = if (phiMax > 0f) hMax / sqrt(phiMax) else 0f
    val h = FloatArray(nn) { if (phi[it] > 0f) kh * sqrt(phi[it]) else 0f }
    blur5(h, n, tmp)

    val i00 = IntArray(nn)
    val wx = IntArray(nn)
    val wy = IntArray(nn)
    val ao = IntArray(nn)
    val steps = when {
        n <= 64 -> intArrayOf(1, 2, 3, 5, 8)
        n <= 96 -> intArrayOf(1, 2, 4, 7, 11)
        else -> intArrayOf(1, 2, 4, 7, 11, 15)
    }
    val halo = 9f
    val last = n - 1
    for (y in 0 until n) {
        for (x in 0 until n) {
            val i = y * n + x
            val src = if (mask[i].toInt() != 0) i else if (dOut[i] <= halo) nearIn[i] else -1
            if (src < 0) continue
            val sx = src % n
            val sy = (src - sx) / n
            val xl = if (sx > 0) sx - 1 else 0
            val xr = if (sx < last) sx + 1 else last
            val yu = if (sy > 0) sy - 1 else 0
            val yd = if (sy < last) sy + 1 else last
            var nx = -(h[sy * n + xr] - h[sy * n + xl]) / (2f * u)
            var ny = -(h[yd * n + sx] - h[yu * n + sx]) / (2f * u)
            var nz = 1f
            var len = sqrt(nx * nx + ny * ny + 1f)
            nx /= len; ny /= len; nz /= len
            val dd = max(0f, sd[src])
            if (dd < 2f) {
                var gx = sd[sy * n + xr] - sd[sy * n + xl]
                var gy = sd[yd * n + sx] - sd[yu * n + sx]
                var gl = sqrt(gx * gx + gy * gy)
                if (gl == 0f) gl = 1f
                gx /= gl; gy /= gl
                val w = 0.7f * (1f - dd / 2f)
                nx += w * (-gx - nx); ny += w * (-gy - ny); nz += w * (0f - nz)
                len = sqrt(nx * nx + ny * ny + nz * nz)
                if (len == 0f) len = 1f
                nx /= len; ny /= len; nz /= len
            }
            val h0 = h[src]
            var occ = 0f
            for (d in 0 until 8) {
                var m = 0f
                for (r in steps) {
                    val qx = (sx + DX[d] * r).coerceIn(0, last)
                    val qy = (sy + DY[d] * r).coerceIn(0, last)
                    val t = (h[qy * n + qx] - h0) / (r * u * DL[d])
                    if (t > m) m = t
                }
                occ += m / sqrt(1f + m * m)
            }
            val e = 1f - min(1f, dd / 3f)
            val edge = 1f - 0.2f * e * e
            val aoLin = (1f - 0.9f * occ / 8f).coerceAtLeast(0f).pow(1.5f) * edge
            ao[i] = max(1, (255f * aoLin.pow(1f / 2.2f)).roundToInt()).coerceAtMost(255)
            val fx = (nx * 0.5f + 0.5f) * (M - 1)
            val fy = (ny * 0.5f + 0.5f) * (M - 1)
            val cx = fx.toInt().coerceIn(0, M - 2)
            val cy = fy.toInt().coerceIn(0, M - 2)
            i00[i] = cy * M + cx
            wx[i] = (255f * (fx - cx).coerceIn(0f, 1f)).roundToInt()
            wy[i] = (255f * (fy - cy).coerceIn(0f, 1f)).roundToInt()
        }
    }
    return BotAvatarForm(n, i00, wx, wy, ao)
}

private fun rasterizeBotAvatarOutline(path: Path, n: Int): IntArray {
    val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    val u = (SPAN / n).toFloat()
    c.scale(1f / u, 1f / u)
    c.translate(PAD.toFloat(), PAD.toFloat())
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = AndroidColor.WHITE
        style = Paint.Style.FILL
    }
    c.drawPath(path, p)
    val pixels = IntArray(n * n)
    bmp.getPixels(pixels, 0, n, 0, 0, n, n)
    bmp.recycle()
    return IntArray(n * n) { (pixels[it] ushr 24) and 0xFF }
}

internal fun botAvatarTier(devicePx: Double): Int = when {
    devicePx <= 110.0 -> 64
    devicePx <= 240.0 -> 96
    else -> 128
}

private data class FormKey(val key: String, val n: Int, val halfDepth: Int)

private val formCache = ConcurrentHashMap<FormKey, BotAvatarForm>()
private val pendingForms = ConcurrentHashMap.newKeySet<FormKey>()
private val bakeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

internal fun formFor(key: String, path: Path, n: Int, halfDepth: Double, sync: Boolean): BotAvatarForm? {
    val id = FormKey(key, n, halfDepth.roundToInt())
    formCache[id]?.let { return it }
    if (sync) {
        val form = bakeBotAvatarForm(rasterizeBotAvatarOutline(path, n), n, halfDepth)
        if (formCache.size >= 48) formCache.clear()
        formCache[id] = form
        return form
    }
    if (pendingForms.add(id)) {
        val pathCopy = Path(path)
        bakeScope.launch {
            try {
                val form = bakeBotAvatarForm(rasterizeBotAvatarOutline(pathCopy, n), n, halfDepth)
                if (formCache.size >= 48) formCache.clear()
                formCache[id] = form
            } finally {
                pendingForms.remove(id)
            }
        }
    }
    return null
}

internal fun warmBotAvatarPlastic(type: BotAvatarType, devicePx: Double = 160.0, depth: Double = 0.65) {
    val n = botAvatarTier(devicePx)
    formFor(type.key, type.shapePath, n, 15.0 * depth, sync = false)
    type.partsPath?.let { formFor("${type.key}:parts", it, n, 15.0 * depth * 0.4, sync = false) }
}

private const val TONE_N = 2048
private const val TONE_MAX = 2.5
private const val TONE_SCALE = TONE_N / TONE_MAX
private val toneLut = FloatArray(TONE_N) { i ->
    val v = (i + 0.5) / TONE_SCALE
    val y = if (v <= 0.75) v else 0.75 + 0.25 * (1.0 - exp(-(v - 0.75) / 0.25))
    (255.0 * if (y <= 0.0031308) 12.92 * y else 1.055 * y.pow(1.0 / 2.4) - 0.055).toFloat()
}

private fun tone(v: Double): Float = when {
    v <= 0.0 -> toneLut[0]
    v >= TONE_MAX -> toneLut[TONE_N - 1]
    else -> toneLut[(v * TONE_SCALE).toInt()]
}

private const val POW_N = 1024
private val powLuts = ConcurrentHashMap<Int, DoubleArray>()
private fun powLut(e: Int): DoubleArray = powLuts.getOrPut(e) {
    if (powLuts.size > 16) powLuts.clear()
    DoubleArray(POW_N + 1) { (it.toDouble() / POW_N).pow(e.toDouble()) }
}

internal data class BotAvatarMaterial(val shadow: Double, val highlight: Double, val spread: Double, val rim: Double)

internal class CapFrame(
    val lx: Double, val ly: Double, val lz: Double,
    val vx: Double, val vy: Double, val vz: Double,
    val hx: Double, val hy: Double, val hz: Double,
    val ux: Double, val uy: Double, val uz: Double,
    val wx: Double, val wy: Double, val wz: Double,
    val ax: Double, val ay: Double, val az: Double,
    val bx: Double, val by: Double, val bz: Double,
)

private fun smoothstep(a: Double, b: Double, v: Double): Double {
    val t = when {
        v <= a -> 0.0
        v >= b -> 1.0
        else -> (v - a) / (b - a)
    }
    return t * t * (3.0 - 2.0 * t)
}

private fun soft(w: Double, s: Double, x: Double): Double = 1.0 - smoothstep(w - s, w + s, x)

private fun buildMatcap(out: FloatArray, c: DoubleArray, f: CapFrame, p: BotAvatarMaterial) {
    val mx = max(c[0], max(c[1], max(c[2], 0.05)))
    val amb = max(0.03, 0.30 - 0.15 * p.shadow)
    val amb0 = amb * (c[0] / mx); val amb1 = amb * (c[1] / mx); val amb2 = amb * (c[2] / mx)
    val wrap = 0.15 + 0.14 * p.spread
    val kd = 0.85
    val e1 = min(90, (110.0 / p.spread.pow(1.3)).roundToInt())
    val e2 = max(2, (8.0 / p.spread).roundToInt())
    val lut1 = powLut(e1)
    val lut2 = powLut(e2)
    val ks1 = 0.45 * p.highlight
    val ks2 = 0.10 * p.highlight
    val winK = 0.11 * p.highlight
    val rimK = 0.30 * p.rim

    for (j in 0 until M) {
        val ny0 = (j.toDouble() / (M - 1)) * 2.0 - 1.0
        for (i in 0 until M) {
            var nx = (i.toDouble() / (M - 1)) * 2.0 - 1.0
            var ny = ny0
            var r2 = nx * nx + ny * ny
            if (r2 > 1.14) continue
            if (r2 > 1.0) {
                val s = 1.0 / sqrt(r2)
                nx *= s; ny *= s; r2 = 1.0
            }
            val nz = sqrt(1.0 - r2)
            val nl = nx * f.lx + ny * f.ly + nz * f.lz
            val nv = max(0.0, nx * f.vx + ny * f.vy + nz * f.vz)
            val nh = max(0.0, nx * f.hx + ny * f.hy + nz * f.hz)
            val dif = ((nl + wrap) / (1.0 + wrap)).coerceIn(0.0, 1.0)
            val q = 1.0 - nv
            val q2 = q * q
            val f3 = q2 * q
            val f5 = f3 * q2
            val ni = (nh * POW_N).toInt().coerceIn(0, POW_N)
            val spec = (ks1 * lut1[ni] + ks2 * lut2[ni]) * (1.0 + 3.0 * f5)
            val rx = 2.0 * nv * nx - f.vx
            val ry = 2.0 * nv * ny - f.vy
            val rz = 2.0 * nv * nz - f.vz
            val sky = 0.45 + 0.55 * smoothstep(-0.4, 0.6, rx * f.ux + ry * f.uy + rz * f.uz)
            val rw = rx * f.wx + ry * f.wy + rz * f.wz
            var win = 0.0
            if (rw > 0.5) {
                val ra = (rx * f.ax + ry * f.ay + rz * f.az) / rw
                val rb = (rx * f.bx + ry * f.by + rz * f.bz) / rw
                win = soft(0.34, 0.12, abs(ra)) * soft(0.12, 0.06, abs(rb))
            }
            val env = rimK * f3 * sky + winK * win
            val k = (j * M + i) * 3
            // Warm studio environment harmonised with NOEMA's Cream canvas
            out[k] = tone(c[0] * (amb0 + kd * dif) + spec * 1.0 + env * 0.98)
            out[k + 1] = tone(c[1] * (amb1 + kd * dif) + spec * 0.98 + env * 0.96)
            out[k + 2] = tone(c[2] * (amb2 + kd * dif) + spec * 0.94 + env * 0.92)
        }
    }
}

private fun sampleMatcap(mc: FloatArray, nx: Double, ny: Double, out: DoubleArray) {
    val fx = (nx * 0.5 + 0.5) * (M - 1)
    val fy = (ny * 0.5 + 0.5) * (M - 1)
    val cx = fx.toInt().coerceIn(0, M - 2)
    val cy = fy.toInt().coerceIn(0, M - 2)
    val x = fx - cx; val y = fy - cy
    val b = (cy * M + cx) * 3
    val rStride = M * 3
    val w00 = (1.0 - x) * (1.0 - y); val w10 = x * (1.0 - y); val w01 = (1.0 - x) * y; val w11 = x * y
    for (ch in 0 until 3) {
        out[ch] = mc[b + ch] * w00 + mc[b + 3 + ch] * w10 + mc[b + rStride + ch] * w01 + mc[b + rStride + 3 + ch] * w11
    }
}

private fun shadeTexels(form: BotAvatarForm, mc: FloatArray, px: IntArray, aoMul: FloatArray) {
    val nn = form.n * form.n
    val rStride = M * 3
    val i00 = form.i00
    val wx = form.wx
    val wy = form.wy
    val ao = form.ao
    for (i in 0 until nn) {
        val a = ao[i]
        if (a == 0) {
            px[i] = 0
            continue
        }
        val m = aoMul[a]
        val b = i00[i] * 3
        val x = wx[i] * (1f / 255f)
        val y = wy[i] * (1f / 255f)
        val w00 = (1f - x) * (1f - y) * m
        val w10 = x * (1f - y) * m
        val w01 = (1f - x) * y * m
        val w11 = x * y * m
        val r = (mc[b] * w00 + mc[b + 3] * w10 + mc[b + rStride] * w01 + mc[b + rStride + 3] * w11 + 0.5f).toInt().coerceIn(0, 255)
        val g = (mc[b + 1] * w00 + mc[b + 4] * w10 + mc[b + rStride + 1] * w01 + mc[b + rStride + 4] * w11 + 0.5f).toInt().coerceIn(0, 255)
        val bl = (mc[b + 2] * w00 + mc[b + 5] * w10 + mc[b + rStride + 2] * w01 + mc[b + rStride + 5] * w11 + 0.5f).toInt().coerceIn(0, 255)
        px[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }
}

internal class PlasticRig(
    val cy: Double, val sy: Double, val cp: Double, val sp: Double,
    val facing: Double, val roll: Double, val halfDepth: Double, val cap: Double,
    val lx: Double, val ly: Double, val dev: Double, val still: Boolean,
)

private fun norm3(x: Double, y: Double, z: Double): Triple<Double, Double, Double> {
    val l = sqrt(x * x + y * y + z * z).let { if (it == 0.0) 1.0 else it }
    return Triple(x / l, y / l, z / l)
}

private fun capFrame(r: PlasticRig): CapFrame {
    val cr = cos(r.roll); val sr = sin(r.roll)
    val lx = cr * r.lx + sr * r.ly
    val ly = -sr * r.lx + cr * r.ly
    val mirror = if (r.facing < 0.0) -1.0 else 1.0
    val zf = mirror * min(1.0, abs(r.facing) / 0.16)
    val cy = r.cy; val sy = r.sy; val cp = r.cp; val sp = r.sp
    fun local(x: Double, y: Double, z: Double, zk: Double) =
        norm3(cy * x + sy * sp * y - sy * cp * z, cp * y + sp * z, zk * (sy * x - cy * sp * y + cy * cp * z))

    val (flx, fly, flz) = local(E_XY * lx, E_XY * ly, E_Z, zf)
    val (fvx, fvy, fvz) = local(0.0, 0.0, 1.0, mirror)
    val (fhx, fhy, fhz) = norm3(flx + fvx, fly + fvy, flz + fvz)
    val (fux, fuy, fuz) = local(lx, ly, 0.0, mirror)
    val cw = cos(80.0 * PI / 180.0); val sw = sin(80.0 * PI / 180.0)
    val wx0 = cw * lx - sw * ly; val wy0 = sw * lx + cw * ly
    val (wsx, wsy, wsz) = norm3(0.55 * wx0, 0.55 * wy0, 0.83)
    val (asx, asy, asz) = norm3(wsy, -wsx, 0.0)
    val bsx = wsy * asz - wsz * asy; val bsy = wsz * asx - wsx * asz; val bsz = wsx * asy - wsy * asx
    val (fwx, fwy, fwz) = local(wsx, wsy, wsz, mirror)
    val (fax, fay, faz) = local(asx, asy, asz, mirror)
    val (fbx, fby, fbz) = local(bsx, bsy, bsz, mirror)
    return CapFrame(flx, fly, flz, fvx, fvy, fvz, fhx, fhy, fhz, fux, fuy, fuz, fwx, fwy, fwz, fax, fay, faz, fbx, fby, fbz)
}

internal class PlasticState {
    var n = 0
    val mc = FloatArray(MM * 3)
    var hasL = false
    var lx0 = 0.0; var ly0 = 0.0; var lz0 = 0.0
    var vx0 = 0.0; var vy0 = 0.0; var vz0 = 0.0
    var lx = Double.NaN; var ly = Double.NaN
    var base: BotColor? = null
    var shadow = Double.NaN; var highlight = Double.NaN; var spread = Double.NaN; var rim = Double.NaN
    var version = 0
    val mcPrev = FloatArray(MM * 3)
    val mcMix = FloatArray(MM * 3)
    var mixVersion = 0
    var blendT = 1.0
    var blendFrames = 1
    var sinceBuild = 0
    var imgVersion = -1
    var imgAoK = Double.NaN
    var imgForm: BotAvatarForm? = null
    var aoK = -1.0
    val aoMul = FloatArray(256)
    var pixels: IntArray? = null
    var bitmap: Bitmap? = null
    var bitmapShader: BitmapShader? = null
    var nearShader: Shader? = null
    var rimShader: Shader? = null
    var farShader: Shader? = null
}

private fun moved(ax: Double, ay: Double, az: Double, has: Boolean, bx: Double, by: Double, bz: Double): Boolean =
    !has || abs(ax - bx) >= BIN || abs(ay - by) >= BIN || abs(az - bz) >= BIN

private fun sideShader(mc: FloatArray, nz: Double, dark: Double): Shader {
    val rr = sqrt(1.0 - nz * nz)
    val k = 1.0 - dark
    val colors = IntArray(CONIC_STOPS + 1)
    val positions = FloatArray(CONIC_STOPS + 1)
    val tmp = DoubleArray(3)
    for (s in 0..CONIC_STOPS) {
        val phi = (s.toDouble() / CONIC_STOPS) * PI * 2.0
        sampleMatcap(mc, rr * cos(phi), rr * sin(phi), tmp)
        val r = floor(tmp[0] * k).toInt().coerceIn(0, 255)
        val g = floor(tmp[1] * k).toInt().coerceIn(0, 255)
        val b = floor(tmp[2] * k).toInt().coerceIn(0, 255)
        colors[s] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        positions[s] = s.toFloat() / CONIC_STOPS
    }
    return SweepGradient(50f, 50f, colors, positions)
}

internal fun drawPlasticCap(
    canvas: Canvas,
    path: Path,
    key: String,
    rig: PlasticRig,
    st: PlasticState,
    base: BotColor,
    mat: BotAvatarMaterial,
    fillPaint: Paint,
    strokePaint: Paint,
): Boolean {
    val n = botAvatarTier(rig.dev)
    val form = formFor(key, path, n, rig.halfDepth, sync = rig.still) ?: return false
    val f = capFrame(rig)
    val lLen = sqrt(f.lx * f.lx + f.ly * f.ly)
    val lxyX = if (lLen < 0.05) 0.0 else f.lx / lLen
    val lxyY = if (lLen < 0.05) -1.0 else f.ly / lLen

    if (moved(f.lx, f.ly, f.lz, st.hasL, st.lx0, st.ly0, st.lz0) ||
        moved(f.vx, f.vy, f.vz, st.hasL, st.vx0, st.vy0, st.vz0) ||
        rig.lx != st.lx || rig.ly != st.ly || base != st.base ||
        mat.shadow != st.shadow || mat.highlight != st.highlight || mat.spread != st.spread || mat.rim != st.rim
    ) {
        if (st.version > 0) st.mcMix.copyInto(st.mcPrev)
        buildMatcap(st.mc, base.linear, f, mat)
        if (st.version == 0) {
            st.mc.copyInto(st.mcMix)
            st.blendT = 1.0
        } else {
            st.blendFrames = st.sinceBuild.coerceIn(1, 10)
            st.blendT = 0.0
        }
        st.sinceBuild = 0
        st.mixVersion++
        st.hasL = true
        st.lx0 = f.lx; st.ly0 = f.ly; st.lz0 = f.lz
        st.vx0 = f.vx; st.vy0 = f.vy; st.vz0 = f.vz
        st.lx = rig.lx; st.ly = rig.ly
        st.base = base
        st.shadow = mat.shadow; st.highlight = mat.highlight; st.spread = mat.spread; st.rim = mat.rim
        st.version++
        st.nearShader = null; st.rimShader = null; st.farShader = null
    }
    st.sinceBuild++
    if (st.blendT < 1.0) {
        st.blendT = min(1.0, st.blendT + 1.0 / st.blendFrames)
        val e = (if (st.blendT >= 1.0) 1.0 else st.blendT * st.blendT * (3.0 - 2.0 * st.blendT)).toFloat()
        for (i in 0 until MM * 3) st.mcMix[i] = st.mcPrev[i] + (st.mc[i] - st.mcPrev[i]) * e
        st.mixVersion++
    }
    val aoK = min(1.3, 1.2 * mat.shadow)
    if (aoK != st.aoK) {
        for (a in 0 until 256) st.aoMul[a] = max(0.0, 1.0 - aoK * (1.0 - a / 255.0)).toFloat()
        st.aoK = aoK
    }
    if (st.bitmap == null || st.n != n) {
        st.bitmap?.recycle()
        st.bitmap = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        st.pixels = IntArray(n * n)
        st.n = n
        st.imgVersion = -1
        st.bitmapShader = null
    }
    val bmp = st.bitmap ?: return false
    val px = st.pixels ?: return false
    if (st.imgVersion != st.mixVersion || st.imgAoK != aoK || st.imgForm !== form) {
        shadeTexels(form, st.mcMix, px, st.aoMul)
        bmp.setPixels(px, 0, n, 0, 0, n, n)
        st.imgVersion = st.mixVersion
        st.imgAoK = aoK
        st.imgForm = form
        val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val sm = Matrix()
        val sc = (SPAN / n).toFloat()
        sm.setScale(sc, sc)
        sm.postTranslate((-PAD).toFloat(), (-PAD).toFloat())
        shader.setLocalMatrix(sm)
        st.bitmapShader = shader
    }
    val capShader = st.bitmapShader ?: return false

    if (st.nearShader == null) {
        st.nearShader = sideShader(st.mc, 0.55, 0.0)
        st.rimShader = sideShader(st.mc, 0.0, 0.0)
        st.farShader = sideShader(st.mc, 0.0, min(0.6, 0.25 * mat.shadow))
    }
    val nearS = st.nearShader!!
    val rimS = st.rimShader!!
    val farS = st.farShader!!

    val cy = rig.cy; val sy = rig.sy; val cp = rig.cp; val sp = rig.sp
    val halfDepth = rig.halfDepth; val cap = rig.cap
    val order = if (rig.facing >= 0.0) 1.0 else -1.0
    val sliceMat = Matrix()
    val vals = FloatArray(9)

    fun fillSliceMatrix(j: Int, out: Matrix): Int {
        val k = if (order > 0.0) j else PLASTIC_SLICES - 1 - j
        val z = -1.0 + (2.0 * k) / (PLASTIC_SLICES - 1)
        val s = pillowProfile(z, cap)
        val zn = z * order
        val m0 = (cy * s).toFloat()
        val m1 = (sy * sp * s).toFloat()
        val m3 = (cp * s).toFloat()
        val e = (z * sy * halfDepth - 50.0 * m0).toFloat()
        val fo = (-z * cy * sp * halfDepth - 50.0 * m1 - 50.0 * m3).toFloat()
        vals[0] = m0; vals[1] = 0f; vals[2] = e
        vals[3] = m1; vals[4] = m3; vals[5] = fo
        vals[6] = 0f; vals[7] = 0f; vals[8] = 1f
        out.setValues(vals)
        return if (zn > 0.4) 0 else if (zn >= 0.0) 1 else 2
    }

    // 1. Side slices far -> near
    for (j in 0 until PLASTIC_SLICES - 1) {
        val kind = fillSliceMatrix(j, sliceMat)
        canvas.save()
        canvas.concat(sliceMat)
        fillPaint.shader = when (kind) { 0 -> nearS; 1 -> rimS; else -> farS }
        canvas.drawPath(path, fillPaint)
        canvas.restore()
    }

    // 2. Glossy matcap front cap
    val inv = 1.0 / (cy * cp)
    val dx = sy * halfDepth / cy
    val dy = -sp * halfDepth * inv
    val dl = sqrt(dx * dx + dy * dy)
    val ex = if (dl > 1e-6) (order * dx) / dl else 1.0
    val ey = if (dl > 1e-6) (order * dy) / dl else 0.0
    val lead = 50.0 * cap + sqrt((50.0 * (1.0 - cap)).pow(2.0) + dl * dl)
    val stretch = (lead + 50.0) / 100.0
    val shift = (lead - 50.0) / 2.0
    val a = 1.0 + (stretch - 1.0) * ex * ex
    val b = (stretch - 1.0) * ex * ey
    val d = 1.0 + (stretch - 1.0) * ey * ey

    val capM1 = Matrix().apply {
        setValues(floatArrayOf(
            a.toFloat(), b.toFloat(), (shift * ex - 50.0 * a - 50.0 * b).toFloat(),
            b.toFloat(), d.toFloat(), (shift * ey - 50.0 * b - 50.0 * d).toFloat(),
            0f, 0f, 1f,
        ))
    }
    val capM2 = Matrix().apply {
        setValues(floatArrayOf(
            cy.toFloat(), 0f, 0f,
            (sy * sp).toFloat(), cp.toFloat(), 0f,
            0f, 0f, 1f,
        ))
    }
    capM2.preConcat(capM1)

    canvas.save()
    canvas.concat(capM2)
    fillPaint.shader = capShader
    canvas.drawPath(path, fillPaint)
    fillPaint.shader = null

    // 3. Subtle crisp rim hairline on larger avatars
    if (rig.dev >= 220.0 && mat.rim > 0.0 && mat.highlight > 0.0) {
        canvas.clipPath(path)
        val al = min(0.5, 0.3 * mat.rim * min(1.4, mat.highlight))
        val c0 = BotColor(255.0, 248.0, 238.0).toArgb(al)
        val c1 = BotColor(255.0, 248.0, 238.0).toArgb(0.35 * al)
        val c2 = BotColor(255.0, 248.0, 238.0).toArgb(0.0)
        strokePaint.shader = LinearGradient(
            (50.0 + lxyX * 50.0).toFloat(), (50.0 + lxyY * 50.0).toFloat(),
            (50.0 - lxyX * 50.0).toFloat(), (50.0 - lxyY * 50.0).toFloat(),
            intArrayOf(c0, c1, c2), floatArrayOf(0f, 0.45f, 0.75f), Shader.TileMode.CLAMP,
        )
        strokePaint.strokeWidth = 1.3f
        canvas.drawPath(path, strokePaint)
        strokePaint.shader = null
    }
    canvas.restore()
    return true
}
