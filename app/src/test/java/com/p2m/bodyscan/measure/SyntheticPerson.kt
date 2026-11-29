package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanCapture
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.Landmark
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.PoseFrame
import com.p2m.bodyscan.vision.WorldLandmark
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** True body parameters (cm) of a synthetic person. W = frontal width, D = side depth of the cross-section. */
data class SyntheticSpec(
    val heightCm: Float, val weightKg: Float,
    val chestW: Float, val chestD: Float,
    val waistW: Float, val waistD: Float,
    val hipW: Float, val hipD: Float,
    val thighW: Float, val thighD: Float,
    val armAngleDeg: Float = 25f,
    val skin: Int = 0xFFD9A98A.toInt(), val hair: Int = 0xFF2B1E16.toInt(),
    val top: Int = 0xFF2F6FDE.toInt(), val bottom: Int = 0xFF2A2F3A.toInt(),
    val patternedTop: Boolean = false,
    val worldScale: Float = 1f,
) {
    val trueChest get() = Circumference.ellipse(chestW, chestD)
    val trueWaist get() = Circumference.ellipse(waistW, waistD)
    val trueHip get() = Circumference.ellipse(hipW, hipD)
    val trueThigh get() = Circumference.ellipse(thighW, thighD)
    val shoulderJoint get() = 1.22f * chestW
    val hipJoint get() = 0.52f * hipW
}

enum class View { FRONT, SIDE, BACK }

/**
 * Renders a parametric body (ellipse-profile torso, tapered legs, A-pose arms, head) into PersonMask /
 * CategoryFrame plus matching pose + world landmarks. Everything in cm with "u" = height above the floor.
 */
class SyntheticPerson(val spec: SyntheticSpec, private val fw: Int = 360, private val fh: Int = 480, seed: Long = 7) {
    private val rnd = Random(seed)
    private val H = spec.heightCm
    private val shoulderUp = 0.818f * H
    private val hipUp = 0.53f * H
    private val kneeUp = 0.285f * H
    private val ankleUp = 0.04f * H
    private val noseUp = 0.925f * H
    private val T = shoulderUp - hipUp
    private val crotchUp = shoulderUp - 1.25f * T
    private val headUp = 0.935f * H
    private val upperArm = 0.186f * H
    private val foreArm = 0.146f * H
    private val spread = 6f
    private val calfW = spec.thighW * 0.62f
    private val calfD = spec.thighD * 0.62f

    fun legLengthCm(): Float {
        val f = (hipUp - kneeUp) / (hipUp - ankleUp)
        val dx = spread * f
        val dy = hipUp - kneeUp
        val dx2 = spread * (1f - f)
        val dy2 = kneeUp - ankleUp
        return sqrt(dx * dx + dy * dy) + sqrt(dx2 * dx2 + dy2 * dy2)
    }

    private fun lerpTable(xs: FloatArray, ys: FloatArray, x: Float): Float {
        if (x <= xs.first()) return ys.first()
        if (x >= xs.last()) return ys.last()
        for (i in 0 until xs.size - 1) if (x <= xs[i + 1]) {
            val t = (x - xs[i]) / (xs[i + 1] - xs[i])
            return ys[i] + (ys[i + 1] - ys[i]) * t
        }
        return ys.last()
    }

    private val tKnots = floatArrayOf(-0.14f, -0.06f, 0f, 0.28f, 0.62f, 1.05f, 1.15f, 1.25f)

    /** Torso half extent at height u for the given view; NaN if outside the torso. */
    private fun torsoHalf(u: Float, side: Boolean): Float {
        val t = (shoulderUp - u) / T
        if (t < tKnots.first() || t > tKnots.last()) return Float.NaN
        val cW = if (side) spec.chestD else spec.chestW
        val wW = if (side) spec.waistD else spec.waistW
        val hW = if (side) spec.hipD else spec.hipW
        val neck = if (side) 5.5f else 6f
        val sTop = if (side) spec.chestD * 0.45f else spec.shoulderJoint / 2f
        val ys = floatArrayOf(neck, sTop, cW / 2f * 1.04f, cW / 2f, wW / 2f, hW / 2f, hW / 2f, hW / 2f * 0.95f)
        return lerpTable(tKnots, ys, t)
    }

    private fun legCentre(u: Float, side: Boolean, sign: Int): Float =
        if (side) 0f else sign * (spec.hipJoint / 2f + spread * ((hipUp - u) / (hipUp - ankleUp)).coerceIn(0f, 1f))

    private fun legHalf(u: Float, side: Boolean): Float {
        val thighRow = hipUp - 0.4f * (hipUp - kneeUp)
        val calfRow = kneeUp - 0.3f * (kneeUp - ankleUp)
        val tw = if (side) spec.thighD else spec.thighW
        val cw = if (side) calfD else calfW
        val xs = floatArrayOf(0f, ankleUp, calfRow, kneeUp, thighRow, crotchUp)
        val ys = floatArrayOf(cw / 2f * 0.5f, cw / 2f * 0.55f, cw / 2f, tw / 2f * 0.66f, tw / 2f, tw / 2f * 1.05f)
        return lerpTable(xs, ys, u)
    }

    // region codes
    private companion object {
        const val BG = 0; const val HAIR = 1; const val SKIN_BODY = 2; const val SKIN_FACE = 3
        const val CLOTH_TOP = 4; const val CLOTH_BOTTOM = 14; const val OTHER = 5
    }

    /** Region at (x, u) in cm; BG if outside. Returns the category-ish code (CLOTH_BOTTOM maps to category 4). */
    private fun region(x: Float, u: Float, view: View): Int {
        val side = view == View.SIDE
        // head
        val hx = x / (if (side) 9.5f else 0.05f * H)
        val hy = (u - headUp) / (0.065f * H)
        if (hx * hx + hy * hy <= 1f) {
            return when (view) {
                View.BACK -> HAIR
                View.FRONT -> if (u > headUp + 0.015f * H) HAIR else SKIN_FACE
                View.SIDE -> if (x > 0f || u > headUp + 0.015f * H) HAIR else SKIN_FACE
            }
        }
        // neck rectangle
        val neckHalf = if (side) 5.5f else 6f
        if (abs(x) <= neckHalf && u in (shoulderUp + 0.1f * T)..(0.885f * H)) return SKIN_BODY
        // torso
        val th = torsoHalf(u, side)
        if (!th.isNaN() && abs(x) <= th) {
            return if (u >= hipUp) CLOTH_TOP else CLOTH_BOTTOM
        }
        // legs
        if (u <= crotchUp && u >= 0f) {
            val signs = if (side) intArrayOf(1) else intArrayOf(-1, 1)
            for (s in signs) {
                if (abs(x - legCentre(u, side, s)) <= legHalf(u, side)) return if (u >= ankleUp) CLOTH_BOTTOM else OTHER
            }
        }
        // arms (frontal views only; hidden behind the torso in profile)
        if (!side) {
            val a = Math.toRadians(spec.armAngleDeg.toDouble())
            val dirX = sin(a).toFloat(); val dirU = -cos(a).toFloat()
            val len = upperArm + foreArm
            for (s in intArrayOf(-1, 1)) {
                val px = s * spec.shoulderJoint / 2f
                val rx = x - px
                val ru = u - shoulderUp
                val t = ((rx * s * dirX + ru * dirU)).coerceIn(0f, len)
                val cx = px + s * dirX * t
                val cu = shoulderUp + dirU * t
                val r = 4.8f - 1.8f * (t / len)
                val dx = x - cx; val du = u - cu
                if (dx * dx + du * du <= r * r) return if (t <= upperArm) CLOTH_TOP else SKIN_BODY
            }
        }
        return BG
    }

    private fun shade(base: Int, x: Int, y: Int, patternTop: Boolean, altTop: Int, isTop: Boolean): Int {
        var c = base
        if (isTop && patternTop && ((x / 6) % 5 >= 3)) c = altTop
        val grad = 1f + 0.06f * sin(y * 0.05f + x * 0.02f)
        val noise = 1f + (rnd.nextFloat() - 0.5f) * 0.06f
        var f = grad * noise
        val roll = rnd.nextFloat()
        if (roll < 0.01f) f *= 1.5f   // specular highlight
        else if (roll < 0.02f) f *= 0.4f // deep shadow
        fun ch(v: Int) = min(255, max(0, (v * f).toInt()))
        return (0xFF shl 24) or (ch((c shr 16) and 0xFF) shl 16) or (ch((c shr 8) and 0xFF) shl 8) or ch(c and 0xFF)
    }

    private fun altColour(c: Int): Int =
        (0xFF shl 24) or (((c shr 16) and 0xFF) xor 0xE0 shl 16) or (((c shr 8) and 0xFF) xor 0x50 shl 8) or ((c and 0xFF) xor 0xA0)

    /** One rendered frame. [dxPx] horizontal offset, [scaleJitter] relative distance change. */
    fun visionFrame(view: View, index: Int = 0): VisionFrame {
        val jitter = (rnd.nextFloat() - 0.5f) * 0.05f
        val dx = ((rnd.nextFloat() - 0.5f) * 30f)
        val s = fh * 0.9f / H * (1f + jitter)
        val floorPx = fh * 0.95f
        val cxPx = fw / 2f + dx
        val cat = ByteArray(fw * fh)
        val argb = IntArray(fw * fh)
        val mask = ByteArray(fw * fh)
        val bgColour = 0xFF808080.toInt()
        val altTop = altColour(spec.top)
        for (y in 0 until fh) for (x in 0 until fw) {
            val i = y * fw + x
            val xc = (x + 0.5f - cxPx) / s
            val u = (floorPx - (y + 0.5f)) / s
            val r = region(xc, u, view)
            if (r == BG) { argb[i] = bgColour; continue }
            mask[i] = 1
            val (category, base) = when (r) {
                HAIR -> 1 to spec.hair
                SKIN_BODY -> 2 to spec.skin
                SKIN_FACE -> 3 to spec.skin
                CLOTH_TOP -> 4 to spec.top
                CLOTH_BOTTOM -> 4 to spec.bottom
                else -> 5 to 0xFF202020.toInt()
            }
            cat[i] = category.toByte()
            argb[i] = shade(base, x, y, spec.patternedTop, altTop, r == CLOTH_TOP)
        }
        val pose = poseFrame(view, index, s, floorPx, cxPx)
        return VisionFrame(pose, PersonMask(fw, fh, mask), CategoryFrame(fw, fh, cat, argb))
    }

    private fun poseFrame(view: View, index: Int, s: Float, floorPx: Float, cxPx: Float): PoseFrame {
        val side = view == View.SIDE
        // landmark -> (x cm, u cm)
        val pts = Array(Lm.COUNT) { floatArrayOf(0f, noseUp) }
        fun set(i: Int, x: Float, u: Float) { pts[i] = floatArrayOf(x, u) }
        val noseX = if (side) -9f else 0f
        set(Lm.NOSE, noseX, noseUp)
        set(Lm.L_EYE, noseX - 2f * (if (side) 0f else 1f), 0.94f * H); set(Lm.R_EYE, noseX + 2f * (if (side) 0f else 1f), 0.94f * H)
        set(Lm.L_EAR, -7.5f * (if (side) 0f else 1f), 0.935f * H); set(Lm.R_EAR, 7.5f * (if (side) 0f else 1f), 0.935f * H)
        val a = Math.toRadians(spec.armAngleDeg.toDouble())
        for ((sign, idx) in listOf(-1 to 0, 1 to 1)) {
            val xs = if (side) 0f else sign.toFloat()
            fun lm(l: Int, r: Int) = if (idx == 0) l else r
            set(lm(Lm.L_SHOULDER, Lm.R_SHOULDER), xs * spec.shoulderJoint / 2f, shoulderUp)
            set(lm(Lm.L_ELBOW, Lm.R_ELBOW), if (side) 0f else sign * (spec.shoulderJoint / 2f + sin(a).toFloat() * upperArm), shoulderUp - cos(a).toFloat() * upperArm)
            val len = upperArm + foreArm
            set(lm(Lm.L_WRIST, Lm.R_WRIST), if (side) 0f else sign * (spec.shoulderJoint / 2f + sin(a).toFloat() * len), shoulderUp - cos(a).toFloat() * len)
            set(lm(Lm.L_HIP, Lm.R_HIP), xs * spec.hipJoint / 2f, hipUp)
            set(lm(Lm.L_KNEE, Lm.R_KNEE), legCentre(kneeUp, side, sign), kneeUp)
            set(lm(Lm.L_ANKLE, Lm.R_ANKLE), legCentre(ankleUp, side, sign), ankleUp)
            set(lm(Lm.L_HEEL, Lm.R_HEEL), legCentre(ankleUp, side, sign), 0.025f * H)
            set(lm(Lm.L_FOOT, Lm.R_FOOT), legCentre(ankleUp, side, sign) + (if (side) -10f else 0f), 0.01f * H)
        }
        val img = pts.map { p ->
            Landmark(
                (cxPx + p[0] * s) / fw + (rnd.nextFloat() - 0.5f) * 0.004f,
                (floorPx - p[1] * s) / fh + (rnd.nextFloat() - 0.5f) * 0.004f,
                0f, 0.95f,
            )
        }
        val ws = spec.worldScale
        val world = pts.map { p ->
            val n = { (rnd.nextFloat() - 0.5f) * 0.012f }
            val wx = if (side) n() else p[0] / 100f * ws + n()
            val wz = if (side) p[0] / 100f * ws + n() else n()
            WorldLandmark(wx, -(p[1] - hipUp) / 100f * ws + n(), wz, 0.95f)
        }
        return PoseFrame(1000L * index, img, world, fw, fh)
    }

    /** A full capture: FRONT, SIDE, BACK and FRONT_FINISH frames. [sideFrames] = 0 simulates a missing side step. */
    fun capture(front: Int = 4, sideFrames: Int = 3, back: Int = 2, finish: Int = 2): ScanCapture {
        fun frames(view: View, n: Int) = List(n) { CapturedFrame(visionFrame(view, it), 0.7f + 0.3f * rnd.nextFloat()) }
        val m = mutableMapOf<ScanStepType, List<CapturedFrame>>()
        m[ScanStepType.FRONT] = frames(View.FRONT, front)
        if (sideFrames > 0) m[ScanStepType.SIDE] = frames(View.SIDE, sideFrames)
        m[ScanStepType.BACK] = frames(View.BACK, back)
        m[ScanStepType.FRONT_FINISH] = frames(View.FRONT, finish)
        return ScanCapture(spec.heightCm, spec.weightKg, m)
    }
}
