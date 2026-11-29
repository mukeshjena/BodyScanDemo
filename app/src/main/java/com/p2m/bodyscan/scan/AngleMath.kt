package com.p2m.bodyscan.scan

import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PoseFrame
import com.p2m.bodyscan.vision.WorldLandmark
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Body yaw from world landmarks (pure).
 *
 * World axes: x right, y down, z away from the camera; landmarks are NOT mirrored (L_* is the person's left).
 * Output convention: 0 = facing the camera, ~90 = turned to the person's right (side), ~180 = back to camera,
 * ~270 = turned to the person's left. Range [0, 360).
 *
 * Derivation: v = R_shoulder - L_shoulder. Facing camera v = (-,0), side-right v = (0,+), back v = (+,0), so
 * yaw = atan2(dz, -dx) (equivalent to the plan's atan2(dz, dx) with the axis flipped so that 0 = front).
 */
object AngleMath {
    private const val RAD_TO_DEG = (180.0 / PI).toFloat()

    fun normalize360(deg: Float): Float {
        var d = deg % 360f
        if (d < 0f) d += 360f
        return if (d >= 360f) 0f else d
    }

    /** Signed shortest difference a - b in (-180, 180]. */
    fun wrapDiff(a: Float, b: Float): Float {
        var d = (a - b) % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    fun angularDistance(a: Float, b: Float): Float = abs(wrapDiff(a, b))

    /** Is [angle] inside [range] (range given in normalised degrees, may not wrap). */
    fun inRange(angle: Float, range: ClosedFloatingPointRange<Float>): Boolean =
        normalize360(angle) in range

    /** Raw yaw from the shoulder line only, [0, 360). Front/back not yet disambiguated. */
    fun rawYawDeg(left: WorldLandmark, right: WorldLandmark): Float {
        val dx = right.x - left.x
        val dz = right.z - left.z
        return normalize360(atan2(dz, -dx) * RAD_TO_DEG)
    }

    /**
     * Evidence that the person faces the camera (+1) or has the back to it (-1), 0 = unknown.
     * Uses nose visibility (a back-turned head hides the nose) and nose depth relative to the shoulder mid-point
     * (a front-facing nose is closer to the camera, i.e. smaller z).
     */
    fun frontEvidence(world: List<WorldLandmark>): Float {
        if (world.size < Lm.COUNT) return 0f
        val nose = world[Lm.NOSE]
        val ls = world[Lm.L_SHOULDER]
        val rs = world[Lm.R_SHOULDER]
        val visTerm = (2f * (nose.visibility - 0.5f)).coerceIn(-1f, 1f)
        val midZ = (ls.z + rs.z) / 2f
        val zTerm = ((midZ - nose.z) / 0.08f).coerceIn(-1f, 1f)
        return (0.5f * visTerm + 0.5f * zTerm).coerceIn(-1f, 1f)
    }

    /**
     * Fix a front/back label flip: if the evidence clearly says front but the shoulder line reads as "back"
     * (or vice versa), add 180. Near-profile readings (60..120 / 240..300) are left alone.
     */
    fun resolveFrontBack(rawYaw: Float, evidence: Float, minEvidence: Float = 0.25f): Float {
        val y = normalize360(rawYaw)
        val readsBack = y > 120f && y < 240f
        val readsFront = y < 60f || y > 300f
        return when {
            evidence >= minEvidence && readsBack -> normalize360(y + 180f)
            evidence <= -minEvidence && readsFront -> normalize360(y + 180f)
            else -> y
        }
    }

    fun yawDeg(world: List<WorldLandmark>, minShoulderVisibility: Float = 0.3f): Float? {
        if (world.size < Lm.COUNT) return null
        val l = world[Lm.L_SHOULDER]
        val r = world[Lm.R_SHOULDER]
        if (l.visibility < minShoulderVisibility || r.visibility < minShoulderVisibility) return null
        return resolveFrontBack(rawYawDeg(l, r), frontEvidence(world))
    }

    fun yawDeg(pose: PoseFrame): Float? = if (pose.hasPerson) yawDeg(pose.world) else null
}

/** Tiny One-Euro filter for scalars (duplicated on purpose; the vision agent has its own). */
class ScalarOneEuro(
    private val minCutoff: Double = 1.5,
    private val beta: Double = 0.05,
    private val dCutoff: Double = 1.0,
) {
    private var lastT = 0.0
    private var lastX = 0.0
    private var lastDx = 0.0
    private var initialised = false

    fun reset() { initialised = false }

    private fun alpha(cutoff: Double, dt: Double): Double {
        val tau = 1.0 / (2.0 * PI * cutoff)
        return 1.0 / (1.0 + tau / dt)
    }

    fun filter(tSeconds: Double, x: Double): Double {
        if (!initialised) {
            initialised = true; lastT = tSeconds; lastX = x; lastDx = 0.0
            return x
        }
        val dt = (tSeconds - lastT).coerceAtLeast(1e-3)
        val dx = (x - lastX) / dt
        val aD = alpha(dCutoff, dt)
        val dxHat = aD * dx + (1 - aD) * lastDx
        val cutoff = minCutoff + beta * abs(dxHat)
        val a = alpha(cutoff, dt)
        val xHat = a * x + (1 - a) * lastX
        lastT = tSeconds; lastX = xHat; lastDx = dxHat
        return xHat
    }
}

/** Smooths a wrapping angle: unwraps relative to the previous output so 359 -> 1 does not jump. */
class AngleSmoother(minCutoff: Double = 1.5, beta: Double = 0.05) {
    private val filter = ScalarOneEuro(minCutoff, beta)
    private var unwrapped: Float? = null

    fun reset() { filter.reset(); unwrapped = null }

    /** @return smoothed angle in [0, 360). */
    fun update(tSeconds: Double, angleDeg: Float): Float {
        val prev = unwrapped
        val target = if (prev == null) angleDeg else prev + AngleMath.wrapDiff(angleDeg, AngleMath.normalize360(prev))
        val out = filter.filter(tSeconds, target.toDouble()).toFloat()
        unwrapped = out
        return AngleMath.normalize360(out)
    }
}
