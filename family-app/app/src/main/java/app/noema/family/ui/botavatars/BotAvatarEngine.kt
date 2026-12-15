package app.noema.family.ui.botavatars

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/*
 * Line-for-line Kotlin port of BotAvatarsKit's `BotAvatarEngine.swift`:
 * idle glances, blinks, winks, eye darts, idle jumps/flips, working hops + every-3rd spin + laugh,
 * sleeping head-nod + slow breath, tap poke(), and jelly spring physics.
 */

private val BOT_STATES = arrayOf(BotAvatarState.DEFAULT, BotAvatarState.WORKING, BotAvatarState.SLEEPING)
private const val HOP_T = 0.68
private const val HOP_SPIN_H = 26.0
private const val FLIP_PRE = 0.2
private const val HOP_EXIT = 0.22
private const val DEG = PI / 180.0
private const val TAU = PI * 2.0

private val SWITCH_TO = mapOf(
    BotAvatarState.DEFAULT to 0.5,
    BotAvatarState.WORKING to 0.45,
    BotAvatarState.SLEEPING to 1.4,
)
private const val SWITCH_FROM_SLEEP = 0.8

private fun flipPre(j: BotAvatarJumpConfig, poked: Boolean): Double =
    if (poked) j.clickSquashTime else FLIP_PRE * j.time

private fun flipDuration(j: BotAvatarJumpConfig, poked: Boolean): Double =
    flipPre(j, poked) + j.time + (if (poked) j.clickSquashTime else j.squashTime) + max(0.0, j.land) + 0.05

private fun squashPulse(u: Double, ease: BotAvatarSquashEase): Double {
    if (u <= 0.0 || u >= 1.0) return 0.0
    val x = when (ease) {
        BotAvatarSquashEase.SHARP -> (1.0 - u) * (1.0 - u)
        BotAvatarSquashEase.SOFT -> sin(PI * u).pow(2.0)
        BotAvatarSquashEase.BOUNCY -> (exp(-3.15 * u) * sin(8.43 * u)) / 0.596
        BotAvatarSquashEase.PULSE -> {
            val k = 7.0 * u
            (k * k * exp(2.0 - k)) / 4.0
        }
    }
    val tail = if (u > 0.85) 1.0 - (u - 0.85) / 0.15 else 1.0
    return x * tail * tail * (3.0 - 2.0 * tail)
}

private fun hopSquash(a: Double): Double {
    val d = min(abs(a), abs(a - 1.0)) / 0.11
    return exp(-d * d)
}

/** The rig's output for one frame. */
class BotAvatarPose {
    var yaw = 0.0
    var pitch = 0.0
    var roll = 0.0
    var x = 0.0
    var y = 0.0
    var sx = 1.0
    var sy = 1.0
    var eyeOpen = 1.0
    var blinkL = 0.0
    var blinkR = 0.0
    var lookX = 0.0
    var lookY = 0.0
    var breath = 0.0
    var laugh = 0.0
    var whirl = 0.0
    var whirlAngle = 0.0
    val w = doubleArrayOf(1.0, 0.0, 0.0)

    companion object {
        fun rest(state: BotAvatarState): BotAvatarPose {
            val r = REST.getValue(state)
            return BotAvatarPose().apply {
                pitch = r.pitch
                roll = r.roll
                y = r.y
                lookX = r.lookX
                lookY = r.lookY
                w[0] = if (state == BotAvatarState.DEFAULT) 1.0 else 0.0
                w[1] = if (state == BotAvatarState.WORKING) 1.0 else 0.0
                w[2] = if (state == BotAvatarState.SLEEPING) 1.0 else 0.0
            }
        }
    }
}

private class Mulberry32(seed: Int) {
    private var a: UInt = run {
        val s = seed.toUInt() * 0x9e3779b1u
        if (s == 0u) 1u else s
    }

    fun next(): Double {
        a += 0x6d2b79f5u
        var t = a
        t = (t xor (t shr 15)) * (t or 1u)
        t = t xor (t + ((t xor (t shr 7)) * (t or 61u)))
        return (t xor (t shr 14)).toDouble() / 4294967296.0
    }
}

private fun approach(cur: Double, target: Double, rate: Double, dt: Double): Double =
    cur + (target - cur) * (1.0 - exp(-rate * dt))

private fun easeInOut(p: Double): Double =
    if (p < 0.5) 4.0 * p * p * p else 1.0 - (-2.0 * p + 2.0).pow(3.0) / 2.0

private fun easeSine(p: Double): Double = 0.5 - 0.5 * cos(PI * p)

private class Wander(
    var amp: Double,
    var holdMin: Double,
    var holdMax: Double,
    var rate: Double,
    val spring: Boolean = false,
) {
    var value = 0.0
    private var vel = 0.0
    private var target = 0.0
    private var next = 0.0

    fun update(t: Double, dt: Double, rand: Mulberry32) {
        if (t >= next) {
            target = (rand.next() * 2.0 - 1.0) * amp
            next = t + holdMin + rand.next() * (holdMax - holdMin)
        }
        if (spring) {
            val w = rate * 1.6
            val z = 0.9
            vel += (w * w * (target - value) - 2.0 * z * w * vel) * dt
            value += vel * dt
        } else {
            value = approach(value, target, rate, dt)
        }
    }

    fun set(amp: Double, holdMin: Double, holdMax: Double, rate: Double) {
        this.amp = amp
        this.holdMin = holdMin
        this.holdMax = holdMax
        this.rate = rate
        next = 0.0
    }
}

private class AnimEvent(var duration: Double) {
    var p = -1.0
    val active: Boolean get() = p >= 0.0
    fun fire() { p = 0.0 }
    fun update(dt: Double) {
        if (p < 0.0) return
        p += dt / duration
        if (p >= 1.0) p = -1.0
    }
}

private data class RestPose(val pitch: Double, val roll: Double, val y: Double, val lookX: Double, val lookY: Double)

private val REST = mapOf(
    BotAvatarState.DEFAULT to RestPose(0.0, 0.0, 0.0, 0.0, 0.0),
    BotAvatarState.WORKING to RestPose(5.0 * DEG, 0.0, 0.0, 0.0, 0.0),
    BotAvatarState.SLEEPING to RestPose(-16.0 * DEG, 6.0 * DEG, 3.0, 0.0, 1.0),
)

/** Simulation rig behind one avatar: advance with [update] and draw [pose]. */
class BotAvatarSim(seed: Double, initialState: BotAvatarState = BotAvatarState.DEFAULT) {
    val pose = BotAvatarPose()
    var state: BotAvatarState = BotAvatarState.DEFAULT
        private set

    private var rand = Mulberry32(floor(seed * 1e6).toInt() + 1)
    private var t = 0.0
    private val wFrom = doubleArrayOf(1.0, 0.0, 0.0)
    private var tr = 1.0
    private var trDuration = 0.5
    private var trSoft = false

    private val yawW = Wander(36.0 * DEG, 1.1, 2.6, 3.0, spring = true)
    private val pitchW = Wander(10.0 * DEG, 1.1, 2.6, 2.6, spring = true)
    private val rollW = Wander(5.0 * DEG, 1.6, 3.2, 2.0, spring = true)
    private val lookXW = Wander(3.6, 0.5, 2.0, 14.0)
    private val lookYW = Wander(2.4, 0.5, 2.0, 14.0)

    private val blink = AnimEvent(0.17)
    private var blinkAt = 0.0
    private var blinkAgain = false
    private var wink = 0

    private val dart = AnimEvent(0.12)
    private var dartAt = 0.0
    private var dartX = 0.0
    private var dartY = 0.0

    private var jump = BotAvatarJumpConfig.Defaults
    private val flip = AnimEvent(flipDuration(BotAvatarJumpConfig.Defaults, false))
    private var flipPoked = false
    private var flipAt = 0.0
    private var flipSide = 1.0

    private val nod = AnimEvent(1.7)
    private var nodAt = 0.0

    private var hopPhase = 0.0
    private var hopCount = 0
    private var hopGain = 0.0

    private val laughEv = AnimEvent(0.8)
    private var laughAt = 0.0

    private var prevYaw = 0.0
    private var jelly = 0.0
    private var jellyV = 0.0
    private var breathPhase = 0.0

    private var ptrX = 0.0; private var ptrY = 0.0; private var ptrS = 0.0
    private var ptrTargetX = 0.0; private var ptrTargetY = 0.0; private var ptrTargetS = 0.0
    private var baseYaw = 0.0

    init {
        t = rand.next() * 10.0
        hopPhase = rand.next()
        breathPhase = rand.next()
        blinkAt = t + 1.0 + rand.next() * 3.0
        flipAt = nextFlip(t, 1.0)
        nodAt = t + 3.0 + rand.next() * 4.0
        dartAt = t + 1.0 + rand.next() * 2.0
        laughAt = t + 0.6 + rand.next() * 1.5
        setState(initialState, immediate = true)
    }

    fun setState(next: BotAvatarState, immediate: Boolean = false) {
        if (next == state && !immediate) return
        val from = state
        state = next
        if (immediate) {
            pose.w[0] = if (next == BotAvatarState.DEFAULT) 1.0 else 0.0
            pose.w[1] = if (next == BotAvatarState.WORKING) 1.0 else 0.0
            pose.w[2] = if (next == BotAvatarState.SLEEPING) 1.0 else 0.0
            tr = 1.0
        } else {
            wFrom[0] = pose.w[0]; wFrom[1] = pose.w[1]; wFrom[2] = pose.w[2]
            tr = 0.0
            trDuration = if (from == BotAvatarState.SLEEPING) SWITCH_FROM_SLEEP else SWITCH_TO.getValue(next)
            trSoft = next == BotAvatarState.SLEEPING || from == BotAvatarState.SLEEPING
        }
        when (next) {
            BotAvatarState.DEFAULT -> {
                yawW.set(36.0 * DEG, 1.1, 2.6, 3.0)
                pitchW.set(10.0 * DEG, 1.1, 2.6, 2.6)
                rollW.set(5.0 * DEG, 1.6, 3.2, 2.0)
                lookXW.set(3.6, 0.5, 2.0, 14.0)
                lookYW.set(2.4, 0.5, 2.0, 14.0)
                flipAt = nextFlip(t, 0.6)
            }
            BotAvatarState.WORKING -> {
                yawW.set(16.0 * DEG, 0.9, 1.8, 4.0)
                pitchW.set(3.0 * DEG, 1.2, 2.4, 3.0)
                rollW.set(0.0, 1.0, 2.0, 3.0)
                lookXW.set(2.0, 0.5, 1.2, 12.0)
                lookYW.set(1.0, 0.5, 1.2, 12.0)
                hopPhase = 0.0
                hopCount = 0
                laughAt = t + 0.5 + rand.next() * 1.2
            }
            BotAvatarState.SLEEPING -> {
                yawW.set(7.0 * DEG, 3.0, 6.0, 0.7)
                pitchW.set(3.0 * DEG, 3.0, 6.0, 0.7)
                rollW.set(2.0 * DEG, 3.0, 6.0, 0.6)
                lookXW.set(0.0, 2.0, 4.0, 2.0)
                lookYW.set(0.0, 2.0, 4.0, 2.0)
                nodAt = t + 2.5 + rand.next() * 4.0
            }
        }
    }

    fun setPointer(x: Double, y: Double, strength: Double) {
        ptrTargetX = x.coerceIn(-1.2, 1.2)
        ptrTargetY = y.coerceIn(-1.2, 1.2)
        ptrTargetS = strength.coerceIn(0.0, 1.0)
    }

    /** A playful hop and full 360° turn right now, whatever the state. */
    fun poke() {
        if (flip.active && flip.p < 0.6) return
        flipPoked = true
        flip.duration = flipDuration(jump, true)
        flipSide = if (rand.next() < 0.5) -1.0 else 1.0
        flip.fire()
        flipAt = nextFlip(t, 1.1)
    }

    fun setJump(j: BotAvatarJumpConfig) {
        val oldEvery = jump.every
        jump = j
        if (j.every != oldEvery) flipAt = nextFlip(t, 1.0)
    }

    private fun nextFlip(now: Double, k: Double): Double {
        val every = jump.every
        return if (every > 0.0) now + every * k * (0.625 + rand.next() * 0.75) else Double.POSITIVE_INFINITY
    }

    fun update(dt0: Double) {
        val dt = min(dt0, 0.05)
        t += dt
        val now = t

        if (tr < 1.0) {
            tr = min(1.0, tr + dt / trDuration)
            val e = if (trSoft) easeSine(tr) else easeInOut(tr)
            for (i in 0 until 3) {
                val target = if (BOT_STATES[i] == state) 1.0 else 0.0
                pose.w[i] = wFrom[i] + (target - wFrom[i]) * e
            }
        }
        val wd = pose.w[0]; val ww = pose.w[1]; val ws = pose.w[2]

        var restPitch = 0.0; var restRoll = 0.0; var restY = 0.0; var restLookX = 0.0; var restLookY = 0.0
        for (i in 0 until 3) {
            val r = REST.getValue(BOT_STATES[i])
            val wi = pose.w[i]
            restPitch += r.pitch * wi
            restRoll += r.roll * wi
            restY += r.y * wi
            restLookX += r.lookX * wi
            restLookY += r.lookY * wi
        }

        yawW.update(now, dt, rand)
        pitchW.update(now, dt, rand)
        rollW.update(now, dt, rand)
        lookXW.update(now, dt, rand)
        lookYW.update(now, dt, rand)

        ptrS = approach(ptrS, ptrTargetS, 8.0, dt)
        ptrX = approach(ptrX, ptrTargetX, 14.0, dt)
        ptrY = approach(ptrY, ptrTargetY, 14.0, dt)
        val ps = ptrS
        val quiet = 1.0 - 0.75 * ps

        baseYaw = approach(baseYaw, yawW.value * quiet + 22.0 * DEG * ptrX * ps, 5.0, dt)
        val basePitch = restPitch + pitchW.value * quiet - 12.0 * DEG * ptrY * ps
        val baseRoll = restRoll + rollW.value * quiet
        val baseY = restY
        val baseLookX = restLookX + lookXW.value * quiet + 4.5 * ptrX * ps
        val baseLookY = restLookY + lookYW.value * quiet + 3.0 * ptrY * ps

        var spin = 0.0; var hopY = 0.0; var sx = 1.0; var sy = 1.0
        var pitchAdd = 0.0; var rollAdd = 0.0; var blinkClose = 0.0
        var lookXAdd = 0.0; var lookYAdd = 0.0; var laugh = 0.0
        var whirl = 0.0; var whirlAngle = 0.0

        fun smooth(a: Double, b: Double, v: Double): Double {
            val x = ((v - a) / (b - a)).coerceIn(0.0, 1.0)
            return x * x * (3.0 - 2.0 * x)
        }
        fun envelope(q: Double): Double = smooth(0.1, 0.26, q) * (1.0 - smooth(0.66, 0.9, q))
        fun ringAngle(q: Double): Double = TAU * (1.5 * q + 0.9 * easeInOut(q))

        if (now >= blinkAt && !blink.active && wd + ww > 0.5) {
            blink.fire()
            blinkAgain = !blinkAgain && rand.next() < 0.22
            wink = if (!blinkAgain && state == BotAvatarState.DEFAULT && rand.next() < 0.14) {
                if (rand.next() < 0.5) -1 else 1
            } else 0
            blink.duration = if (wink != 0) 0.34 else 0.17
            blinkAt = now + if (blinkAgain) 0.28 else 2.2 + rand.next() * 2.6
        }
        blink.update(dt)
        if (blink.active) blinkClose = sin(PI * blink.p)

        if (now >= dartAt && !dart.active && wd + ww > 0.5) {
            dart.fire()
            dartX = (rand.next() * 2.0 - 1.0) * 4.0
            dartY = (rand.next() * 2.0 - 1.0) * 2.0
            dart.duration = 0.25 + rand.next() * 0.45
            dartAt = now + 1.2 + rand.next() * 2.6
        }
        dart.update(dt)
        if (dart.active) {
            val q = dart.p
            val hold = if (q < 0.15) q / 0.15 else if (q > 0.8) (1.0 - q) / 0.2 else 1.0
            lookXAdd += dartX * hold * (wd + ww)
            lookYAdd += dartY * hold * (wd + ww)
        }

        if (state == BotAvatarState.DEFAULT && now >= flipAt && !flip.active) {
            flipPoked = false
            flip.duration = flipDuration(jump, false)
            flipSide = if (rand.next() < 0.5) -1.0 else 1.0
            flip.fire()
            flipAt = nextFlip(now, 1.0)
        }
        flip.update(dt)
        if (flip.active) {
            val j = jump
            val preS = flipPre(j, flipPoked)
            val a = (flip.p * flip.duration - preS) / j.time
            val q = a.coerceIn(0.0, 1.0)
            val arc = sin(PI * q)
            spin += TAU * j.spin * easeInOut(q)
            hopY -= j.height * arc
            val tl = (a - 1.0) * j.time - j.land
            val squashTime = if (flipPoked) j.clickSquashTime else j.squashTime
            val poked = flipPoked
            fun crouch(u: Double): Double = if (poked) u * u * (3.0 - 2.0 * u) else hopSquash(u - 1.0)
            val land = (when {
                a < 0.0 -> crouch(max(0.0, 1.0 + (a * j.time) / preS))
                tl > 0.0 -> squashPulse(tl / squashTime, j.squashEase)
                a < 0.2 -> hopSquash(a)
                else -> 0.0
            }) * j.squash
            sx += 0.16 * land - 0.06 * arc * j.stretch
            sy += -0.18 * land + 0.09 * arc * j.stretch
            rollAdd += flipSide * j.lean * DEG * arc
            if (j.spin > 0.0) {
                laugh = max(laugh, arc)
                whirl = max(whirl, envelope(q))
                whirlAngle = ringAngle(q)
            }
        }

        if (state == BotAvatarState.WORKING) hopGain = ww
        if (hopGain > 0.02 && (state == BotAvatarState.WORKING || hopPhase > 0.0)) {
            hopPhase += dt / HOP_T
            if (hopPhase >= 1.0) {
                if (state == BotAvatarState.WORKING) {
                    hopPhase -= 1.0
                    hopCount += 1
                } else if (hopPhase >= 1.0 + HOP_EXIT) {
                    hopPhase = 0.0
                    hopGain = 0.0
                }
            }
            val g = hopGain
            val q = min(1.0, hopPhase)
            val arc = sin(PI * q)
            val spinning = hopCount % 3 == 2
            val h = if (spinning) HOP_SPIN_H else 18.0
            hopY -= h * arc * g
            val land = hopSquash(hopPhase)
            sx += (0.16 * land - 0.06 * arc) * g
            sy += (-0.18 * land + 0.09 * arc) * g
            if (spinning) {
                spin += TAU * easeInOut(q) * g
                laugh = max(laugh, arc * g)
                if (envelope(q) * g > whirl) {
                    whirl = envelope(q) * g
                    whirlAngle = ringAngle(q)
                }
            }
            rollAdd += (if (hopCount % 2 == 0) 1.0 else -1.0) * 6.0 * DEG * arc * g
        }

        if (state == BotAvatarState.WORKING && now >= laughAt && !laughEv.active) {
            laughEv.fire()
            laughEv.duration = 0.6 + rand.next() * 0.5
            laughAt = now + 1.6 + rand.next() * 2.2
        }
        laughEv.update(dt)
        if (laughEv.active) {
            val q = laughEv.p
            laugh = max(laugh, if (q < 0.18) q / 0.18 else if (q > 0.78) (1.0 - q) / 0.22 else 1.0)
        }

        if (state == BotAvatarState.SLEEPING && now >= nodAt && !nod.active) {
            nod.fire()
            nodAt = now + 4.0 + rand.next() * 4.0
        }
        nod.update(dt)
        if (nod.active) {
            val q = nod.p
            val dip = if (q < 0.72) easeInOut(q / 0.72) else 1.0 - easeInOut((q - 0.72) / 0.28)
            pitchAdd -= 13.0 * DEG * dip * ws
        }

        breathPhase += dt / (3.6 + 1.2 * ws)
        val breath = sin(breathPhase * TAU)
        pose.breath = breath
        sx += breath * (0.008 + 0.014 * ws)
        sy += breath * (0.012 + 0.02 * ws)
        val bob = sin(now * TAU / 3.4) * 2.0 * (1.0 - ws)

        pose.yaw = baseYaw + spin

        var dyaw = baseYaw - prevYaw
        dyaw = (((dyaw + PI) % TAU) + TAU) % TAU - PI
        prevYaw = baseYaw
        val rate = if (dt > 0.0) abs(dyaw) / dt else 0.0
        val jellyTarget = min(0.22, 0.055 * rate)
        val omega = 16.0; val zeta = 0.45
        jellyV += (omega * omega * (jellyTarget - jelly) - 2.0 * zeta * omega * jellyV) * dt
        jelly += jellyV * dt
        val jel = jelly.coerceIn(-0.08, 0.28) * 0.6
        sx *= 1.0 + jel
        sy *= 1.0 - 0.55 * jel

        pose.pitch = basePitch + pitchAdd
        pose.roll = baseRoll + rollAdd
        pose.x = 0.0
        pose.y = baseY + hopY + bob
        pose.sx = sx
        pose.sy = sy
        pose.eyeOpen = 1.0
        pose.laugh = approach(pose.laugh, laugh, 30.0, dt)
        pose.blinkL = if (wink == 1) 0.0 else blinkClose
        pose.blinkR = if (wink == -1) 0.0 else blinkClose
        pose.lookX = baseLookX + lookXAdd
        pose.lookY = baseLookY + lookYAdd
        pose.whirl = whirl
        pose.whirlAngle = whirlAngle
    }
}
