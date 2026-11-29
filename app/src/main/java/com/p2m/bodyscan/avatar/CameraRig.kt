package com.p2m.bodyscan.avatar

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Pure orbit-camera maths for the viewer (avatar turns on a turntable, camera pitches and dollies). */
object CameraRig {
    const val MIN_ZOOM = 0.28f          // multiplier of the fitted distance (closer)
    const val MAX_ZOOM = 1.25f          // (farther)
    const val DEFAULT_ZOOM = 1f
    const val MIN_PITCH = -6f
    const val MAX_PITCH = 38f
    const val DEFAULT_PITCH = 5f
    const val DEFAULT_YAW = 0f
    const val DEG_PER_PIXEL = 0.35f
    const val PITCH_DEG_PER_PIXEL = 0.12f
    const val IDLE_BEFORE_SPIN_S = 2.5f
    const val SPIN_DEG_PER_S = 11f

    /** Visible extents of the fitted view, relative to the avatar height. */
    private const val HALF_HEIGHT_REL = 0.66f
    private const val HALF_WIDTH_REL = 0.40f

    fun clampZoom(z: Float) = max(MIN_ZOOM, min(MAX_ZOOM, z))
    fun clampPitch(p: Float) = max(MIN_PITCH, min(MAX_PITCH, p))

    fun wrapDegrees(d: Float): Float {
        var x = d % 360f
        if (x > 180f) x -= 360f else if (x < -180f) x += 360f
        return x
    }

    /** Point the camera looks at: roughly the visual centre of the body. */
    fun target(heightM: Float) = V3(0f, heightM * 0.50f, 0f)

    /**
     * Distance at which the whole avatar (plus floor margin) fits. [p11] / [p00] are the projection matrix scale terms
     * (1 / tan(half fov) vertical / horizontal) so portrait and landscape both work.
     */
    fun fittedDistance(heightM: Float, p11: Float, p00: Float): Float {
        val v = HALF_HEIGHT_REL * heightM * max(p11, 0.1f)
        val h = HALF_WIDTH_REL * heightM * max(p00, 0.1f)
        return max(v, h) + 0.25f * heightM * 0.5f
    }

    fun eye(target: V3, distance: Float, pitchDeg: Float): V3 {
        val p = Math.toRadians(pitchDeg.toDouble())
        return V3(target.x, target.y + distance * sin(p).toFloat(), target.z + distance * cos(p).toFloat())
    }

    /** True once the user has been idle long enough for the auto-rotate to resume. */
    fun spinActive(idleSeconds: Float) = idleSeconds >= IDLE_BEFORE_SPIN_S

    /** Smooth ramp 0..1 over one second after the idle threshold so the spin eases in. */
    fun spinFactor(idleSeconds: Float): Float = ((idleSeconds - IDLE_BEFORE_SPIN_S)).coerceIn(0f, 1f)
}
