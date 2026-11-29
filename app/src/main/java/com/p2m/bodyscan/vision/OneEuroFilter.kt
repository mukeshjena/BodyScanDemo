package com.p2m.bodyscan.vision

import kotlin.math.PI
import kotlin.math.abs

/**
 * One-Euro filter (Casiez et al. 2012) for a single scalar signal. Pure Kotlin.
 * Low [minCutoff] = more smoothing at rest; higher [beta] = less lag during fast motion.
 */
class OneEuroFilter(
    private val minCutoff: Float = 1.0f,
    private val beta: Float = 0.05f,
    private val dCutoff: Float = 1.0f,
) {
    private var hasPrev = false
    private var xPrev = 0f
    private var dxPrev = 0f
    private var tPrev = 0.0

    fun reset() {
        hasPrev = false
    }

    /** [tSeconds] must be monotonically increasing. Returns the filtered value. */
    fun filter(x: Float, tSeconds: Double): Float {
        if (!hasPrev) {
            hasPrev = true; xPrev = x; dxPrev = 0f; tPrev = tSeconds
            return x
        }
        val dt = (tSeconds - tPrev).toFloat()
        if (dt <= 1e-6f) return xPrev
        tPrev = tSeconds
        val dx = (x - xPrev) / dt
        val dxHat = lowPass(dx, dxPrev, alpha(dCutoff, dt))
        val cutoff = minCutoff + beta * abs(dxHat)
        val xHat = lowPass(x, xPrev, alpha(cutoff, dt))
        xPrev = xHat; dxPrev = dxHat
        return xHat
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }

    private fun lowPass(x: Float, prev: Float, a: Float) = a * x + (1f - a) * prev
}
