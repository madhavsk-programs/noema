package app.noema.family.ui.botavatars

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/*
 * Renderer ported from BotAvatarsKit's `BotAvatarDraw.swift` onto Android Canvas:
 * 3D pillow-extruded solid (plastic matcap + smooth fallback) and spherical living face.
 */

internal const val BOT_AVATAR_OVERSCAN = 1.5
internal const val BOT_AVATAR_RISE = 0.1
private const val SLICES = PLASTIC_SLICES
private const val HALF_DEPTH = 15.0
private const val CAP = 0.9
private const val EYE_GAP = 25.0
private const val EYE_RX = 6.3
private const val FACE_R = 30.0
private const val EYE_STEPS = 8
private val MOUTH_SIN = sin(0.684)
private val MOUTH_COS = cos(0.684)

private fun eyeY(face: BotAvatarFace): Double = if (face == BotAvatarFace.EYES) 1.0 else -3.5

internal data class BotAvatarDrawConfig(
    val path: Path,
    val face: BotAvatarFace,
    val faceX: Double,
    val faceY: Double,
    val faceScale: Double,
    val color: BotColor,
    val ink: BotColor,
    val shading: BotAvatarShading = BotAvatarShading.PLASTIC,
    val shadow: Double = 0.35,
    val highlight: Double = 1.3,
    val depth: Double = 0.65,
    val light: Double = 265.0,
    val rim: Double = 0.5,
    val spread: Double = 1.55,
    val typeKey: String = "clover",
    val still: Boolean = false,
    val parts: Path? = null,
    val partsDepth: Double = 0.4,
    val scale: Double = 2.0,
) {
    companion object {
        fun forType(
            type: BotAvatarType,
            face: BotAvatarFace? = null,
            color: BotColor? = null,
            ink: BotColor? = null,
        ): BotAvatarDrawConfig {
            val preset = type.preset
            val body = color ?: preset.color
            return BotAvatarDrawConfig(
                path = type.shapePath,
                face = face ?: preset.face,
                faceX = preset.faceX,
                faceY = preset.faceY,
                faceScale = preset.faceScale,
                color = body,
                ink = ink ?: body.autoInk,
                typeKey = type.key,
                parts = type.partsPath,
            )
        }
    }
}

private class Palette(val base: BotColor, shadow: Double, highlight: Double) {
    val far: BotColor = base.shade(-0.3 * shadow, 0.05 * shadow)
    val near: BotColor = base.shade(-0.12 * shadow, 0.03 * shadow)
    val smoothColors: IntArray = IntArray(SLICES) { j ->
        val t = j.toDouble() / (SLICES - 1)
        (if (t >= 0.5) base else far.mix(base, t / 0.5)).toArgb()
    }
    val baseArgb = base.toArgb()
}

private data class PaletteKey(val color: BotColor, val shadow: Double, val highlight: Double)
private val paletteCache = ConcurrentHashMap<PaletteKey, Palette>()
private fun paletteFor(color: BotColor, shadow: Double, highlight: Double): Palette {
    val key = PaletteKey(color, shadow, highlight)
    return paletteCache.getOrPut(key) {
        if (paletteCache.size > 100) paletteCache.clear()
        Palette(color, shadow, highlight)
    }
}

internal class BotAvatarRenderState {
    val body = PlasticState()
    val parts = PlasticState()
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
}

internal fun drawBotAvatarFrame(
    canvas: Canvas,
    box: Double,
    pose: BotAvatarPose,
    cfg: BotAvatarDrawConfig,
    state: BotAvatarRenderState,
) {
    val full = box * BOT_AVATAR_OVERSCAN
    val s = box / 100.0
    val shadow = cfg.shadow
    val highlight = cfg.highlight
    val halfDepth = HALF_DEPTH * cfg.depth
    val cap = 1.0 - (1.0 - CAP) * cfg.rim
    val spread = cfg.spread
    val la = cfg.light * PI / 180.0
    val lx = sin(la)
    val ly = -cos(la)
    val pal = paletteFor(cfg.color, shadow, highlight)

    val cy0 = cos(pose.yaw); val sy = sin(pose.yaw)
    val cp0 = cos(pose.pitch); val sp = sin(pose.pitch)
    val facing = cy0 * cp0
    fun floorK(v: Double): Double = if (abs(v) < 0.22) (if (v < 0.0) -0.22 else 0.22) else v
    val cy = floorK(cy0); val cp = floorK(cp0)

    val cr = cos(pose.roll); val sr = sin(pose.roll)
    val kx = pose.sx * s; val ky = pose.sy * s
    val lift = 50.0 * (1.0 - pose.sy) * s

    val bodyMat = Matrix().apply {
        setValues(floatArrayOf(
            (cr * kx).toFloat(), (-sr * ky).toFloat(), (full / 2.0 + pose.x * s - sr * lift).toFloat(),
            (sr * kx).toFloat(), (cr * ky).toFloat(), (full / 2.0 + BOT_AVATAR_RISE * box + pose.y * s + cr * lift).toFloat(),
            0f, 0f, 1f,
        ))
    }

    canvas.save()
    canvas.concat(bodyMat)

    val dev = box * cfg.scale
    val mat = BotAvatarMaterial(shadow, highlight, spread, cfg.rim)

    fun drawSolid(path: Path, key: String, st: PlasticState, hd: Double): Boolean {
        if (cfg.shading == BotAvatarShading.PLASTIC) {
            val rig = PlasticRig(cy, sy, cp, sp, facing, pose.roll, hd, cap, lx, ly, dev, cfg.still)
            if (drawPlasticCap(canvas, path, key, rig, st, pal.base, mat, state.fillPaint, state.strokePaint)) {
                return true
            }
        }
        // Smooth pillow fallback while plastic form bakes in background (first ~1-2 frames)
        val order = if (facing >= 0.0) 1.0 else -1.0
        val sliceMat = Matrix()
        val vals = FloatArray(9)
        val union = Path()
        val tmpPath = Path()
        state.fillPaint.shader = null
        for (j in 0 until SLICES) {
            val k = if (order > 0.0) j else SLICES - 1 - j
            val z = -1.0 + (2.0 * k) / (SLICES - 1)
            val ps = pillowProfile(z, cap)
            val m0 = (cy * ps).toFloat()
            val m1 = (sy * sp * ps).toFloat()
            val m3 = (cp * ps).toFloat()
            val e = (z * sy * hd - 50.0 * m0).toFloat()
            val fo = (-z * cy * sp * hd - 50.0 * m1 - 50.0 * m3).toFloat()
            vals[0] = m0; vals[1] = 0f; vals[2] = e
            vals[3] = m1; vals[4] = m3; vals[5] = fo
            vals[6] = 0f; vals[7] = 0f; vals[8] = 1f
            sliceMat.setValues(vals)
            canvas.save()
            canvas.concat(sliceMat)
            state.fillPaint.color = if (cfg.shading == BotAvatarShading.FLAT) pal.baseArgb else pal.smoothColors[j]
            canvas.drawPath(path, state.fillPaint)
            canvas.restore()
            if (cfg.shading != BotAvatarShading.FLAT) {
                path.transform(sliceMat, tmpPath)
                union.addPath(tmpPath)
            }
        }
        if (cfg.shading != BotAvatarShading.FLAT) {
            canvas.save()
            canvas.clipPath(union)
            val ha = min(1.0, 0.24 * highlight)
            state.fillPaint.shader = RadialGradient(
                (lx * 37.0).toFloat(), (ly * 37.0).toFloat(), (62.0 * spread).toFloat(),
                intArrayOf(
                    BotColor(255.0, 255.0, 255.0).toArgb(ha),
                    BotColor(255.0, 255.0, 255.0).toArgb(ha * 0.23),
                    0,
                ),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP,
            )
            canvas.drawRect(-120f, -120f, 120f, 120f, state.fillPaint)
            state.fillPaint.shader = null
            canvas.restore()
        }
        return false
    }

    cfg.parts?.let { drawSolid(it, "${cfg.typeKey}:parts", state.parts, halfDepth * cfg.partsDepth) }
    val plasticDone = drawSolid(cfg.path, cfg.typeKey, state.body, halfDepth)

    if (facing > -0.2) {
        canvas.save()
        canvas.translate((cfg.faceX - 50.0).toFloat(), (cfg.faceY - 50.0).toFloat())
        canvas.scale(cfg.faceScale.toFloat(), cfg.faceScale.toFloat())
        drawFace(canvas, pose, cfg, if (plasticDone) 0.93 else 1.0, state.fillPaint, state.strokePaint)
        canvas.restore()
    }

    canvas.restore()
}

private data class OnSphere(val x: Double, val y: Double, val sx: Double, val sy: Double, val z: Double)

private fun onSphere(x: Double, y: Double, yaw: Double, pitch: Double): OnSphere {
    val lon = asin((x / FACE_R).coerceIn(-1.0, 1.0)) + yaw
    val lat = asin((-y / FACE_R).coerceIn(-1.0, 1.0)) + pitch
    val cl = cos(lat)
    return OnSphere(FACE_R * sin(lon) * cl, -FACE_R * sin(lat), cos(lon), cl, cos(lon) * cl)
}

private val eyePaths = ConcurrentHashMap<Long, Path>()
private fun eyePath(x0: Double, y0: Double, cy: Double): Path {
    val qx = round(x0 * 50.0).toLong()
    val qy = round(y0 * 50.0).toLong()
    val qc = round(cy * 50.0).toLong()
    val key = qx + 2000L * qy + 4_000_000L * qc
    return eyePaths.getOrPut(key) {
        if (eyePaths.size > 256) eyePaths.clear()
        val ax = qx / 50.0; val ay = qy / 50.0; val ac = qc / 50.0
        Path().apply {
            moveTo((-ax).toFloat(), ay.toFloat())
            for (i in 1..EYE_STEPS) {
                val t = i.toDouble() / EYE_STEPS
                val mt = 1.0 - t
                val px = (mt * mt * -ax + t * t * ax).toFloat()
                val py = ((mt * mt + t * t) * ay + 2.0 * mt * t * ac).toFloat()
                lineTo(px, py)
            }
        }
    }
}

private data class MouthKey(val hw: Int, val t0: Int, val a: Int, val yt: Int, val ab: Int, val yb: Int)
private val mouthPaths = ConcurrentHashMap<MouthKey, Path>()

private fun mouthPath(hw0: Double, t00: Double, a0: Double, yt0: Double, ab0: Double, yb0: Double): Path {
    fun q(v: Double) = round(v * 50.0).toInt()
    val key = MouthKey(q(hw0), q(t00), q(a0), q(yt0), q(ab0), q(yb0))
    return mouthPaths.getOrPut(key) {
        if (mouthPaths.size > 256) mouthPaths.clear()
        val hw = key.hw / 50.0; val t0 = key.t0 / 50.0; val a = key.a / 50.0
        val yt = key.yt / 50.0; val ab = key.ab / 50.0; val yb = key.yb / 50.0
        val nx = t0 * MOUTH_SIN; val ny = t0 * MOUTH_COS
        val ltx = -hw + nx; val lty = -ny; val rtx = hw - nx; val rty = -ny
        val lbx = -hw - nx; val lby = ny; val rbx = hw + nx; val rby = ny
        val cx = (4.0 / 3.0) * t0 * MOUTH_COS; val cy = (4.0 / 3.0) * t0 * MOUTH_SIN
        Path().apply {
            moveTo(ltx.toFloat(), lty.toFloat())
            cubicTo((-hw + a * hw).toFloat(), (yt - t0).toFloat(), (hw - a * hw).toFloat(), (yt - t0).toFloat(), rtx.toFloat(), rty.toFloat())
            cubicTo((rtx + cx).toFloat(), (rty - cy).toFloat(), (rbx + cx).toFloat(), (rby - cy).toFloat(), rbx.toFloat(), rby.toFloat())
            cubicTo((hw - ab * hw).toFloat(), (yb + t0).toFloat(), (-hw + ab * hw).toFloat(), (yb + t0).toFloat(), lbx.toFloat(), lby.toFloat())
            cubicTo((lbx - cx).toFloat(), (lby - cy).toFloat(), (ltx - cx).toFloat(), (lty - cy).toFloat(), ltx.toFloat(), lty.toFloat())
            close()
        }
    }
}

private fun drawFace(
    canvas: Canvas,
    pose: BotAvatarPose,
    cfg: BotAvatarDrawConfig,
    baseOpacity: Double,
    fillPaint: Paint,
    strokePaint: Paint,
) {
    val wd = pose.w[0]; val ww = pose.w[1]; val ws = pose.w[2]
    val ey = eyeY(cfg.face)
    val half = EYE_GAP / 2.0
    val lx = pose.lookX; val ly = pose.lookY
    val yaw = pose.yaw; val pitch = pose.pitch

    fun at(x: Double, y: Double, draw: (alpha: Double) -> Unit) {
        val q = onSphere(x, y, yaw, pitch)
        if (q.z <= 0.02) return
        val alpha = baseOpacity * min(1.0, q.z * 5.0)
        canvas.save()
        canvas.translate(q.x.toFloat(), q.y.toFloat())
        canvas.scale(max(0.02, q.sx).toFloat(), max(0.02, q.sy).toFloat())
        draw(alpha)
        canvas.restore()
    }

    val open = wd + ww * (1.0 - pose.laugh)
    val laugh = ww * pose.laugh
    val lift = max(0.0, -pose.y) / 26.0
    val sag = 0.5 + 0.5 * pose.breath

    for (side in doubleArrayOf(-1.0, 1.0)) {
        val lid = if (side < 0.0) pose.blinkL else pose.blinkR
        val e = (pose.eyeOpen * (1.0 - lid)).coerceIn(0.0, 1.0)
        val kOpen = open * e; val kShut = open * (1.0 - e); val kLaugh = laugh; val kSleep = ws
        val x0 = kOpen * 0.01 + kShut * 5.4 + kLaugh * 6.2 + kSleep * 6.0
        val y0 = kOpen * 1.1 + kShut * 0.6 + kLaugh * (2.2 - lift * 1.5) + kSleep * (-1.4 + sag)
        val cy = kOpen * -3.3 + kShut * 0.6 + kLaugh * (-11.4 - 4.0 * lift) + kSleep * (5.4 + 2.0 * sag)
        val w = kOpen * EYE_RX * 2.0 + kShut * 2.8 + kLaugh * 4.4 + kSleep * 4.0
        val dx = lx * (kOpen + 0.5 * (kShut + kLaugh))
        val dy = ly * (kOpen + 0.5 * kShut)
        at(side * half + dx, ey + dy) { alpha ->
            strokePaint.shader = null
            strokePaint.color = cfg.ink.toArgb(alpha)
            strokePaint.strokeWidth = w.toFloat()
            canvas.drawPath(eyePath(x0, y0, cy), strokePaint)
        }
    }

    if (cfg.face == BotAvatarFace.MOUTH) {
        val mx = lx * 0.35
        val kd = (0.6 + 0.4 * wd) * (1.0 + 0.06 * pose.breath)
        val kw = (0.6 + 0.4 * ww) * (1.0 + (0.25 * max(0.0, -pose.y)) / 26.0)
        val r = 2.7 * ws * (1.0 + 0.25 * pose.breath)
        fun b(d: Double, w: Double, s: Double) = wd * d + ww * w + ws * s
        val mp = mouthPath(
            hw0 = b(6.5 * kd, 9.5 * kw, r),
            t00 = b(1.9, 0.0, 0.0),
            a0 = b(2.0 / 3.0, 2.0 / 3.0, 0.0),
            yt0 = b(3.53 * kd, 1.6 * kw, (-4.0 * r) / 3.0),
            ab0 = b(2.0 / 3.0, 0.0, 0.0),
            yb0 = b(3.53 * kd, 17.3 * kw, (4.0 * r) / 3.0),
        )
        at(mx, b(12.5, 11.6, 15.5)) { alpha ->
            fillPaint.shader = null
            fillPaint.color = cfg.ink.toArgb(alpha)
            canvas.drawPath(mp, fillPaint)
        }
    }
}
