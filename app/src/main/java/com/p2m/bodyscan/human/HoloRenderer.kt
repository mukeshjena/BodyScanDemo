package com.p2m.bodyscan.human

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders the fitted body as a glowing "hologram" figure: translucent blue shell with rim light, soft specular
 * highlights, depth cue (nearer = brighter), a crisp edge, an outer glow and an optional scan band above the head.
 * Pure Kotlin (software rasteriser), so it works on the JVM for tests and on Android alike.
 * The outline is the real outline of the fitted body, i.e. it follows the scanned person's height, weight and girths.
 */
object HoloRenderer {
    /** Returns ARGB pixels (w*h): black background, blue hologram. [yawDeg] rotates the body about the vertical axis. */
    fun render(
        pos: FloatArray, nrm: FloatArray, idx: IntArray, w: Int, h: Int,
        yawDeg: Float = 0f, scanBand: Boolean = true, bodyFraction: Float = 0.62f,
    ): IntArray {
        val n = pos.size / 3
        val a = yawDeg * PI.toFloat() / 180f; val c = cos(a); val s = sin(a)
        val rx = FloatArray(n); val ry = FloatArray(n); val rz = FloatArray(n)
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until n) {
            val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
            rx[i] = x * c + z * s; ry[i] = y; rz[i] = -x * s + z * c
            minY = min(minY, y); maxY = max(maxY, y); minZ = min(minZ, rz[i]); maxZ = max(maxZ, rz[i])
        }
        val scale = h * bodyFraction / (maxY - minY)
        val top = h * 0.27f                                   // screen y of the head top
        fun sx(i: Int) = w / 2f + rx[i] * scale
        fun sy(i: Int) = top + (maxY - ry[i]) * scale
        val zbuf = FloatArray(w * h) { -1e9f }
        val shade = FloatArray(w * h); val cover = FloatArray(w * h); val depthN = FloatArray(w * h)
        val zr = max(1e-4f, maxZ - minZ)
        var t = 0
        while (t < idx.size) {
            val ia = idx[t]; val ib = idx[t + 1]; val ic = idx[t + 2]; t += 3
            val x0 = sx(ia); val y0 = sy(ia); val x1 = sx(ib); val y1 = sy(ib); val x2 = sx(ic); val y2 = sy(ic)
            val den = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
            if (den > -1e-6f && den < 1e-6f) continue
            val bx0 = max(0, min(x0, min(x1, x2)).toInt()); val bx1 = min(w - 1, max(x0, max(x1, x2)).toInt() + 1)
            val by0 = max(0, min(y0, min(y1, y2)).toInt()); val by1 = min(h - 1, max(y0, max(y1, y2)).toInt() + 1)
            for (py in by0..by1) for (px in bx0..bx1) {
                val fx = px + 0.5f; val fy = py + 0.5f
                val l0 = ((y1 - y2) * (fx - x2) + (x2 - x1) * (fy - y2)) / den
                val l1 = ((y2 - y0) * (fx - x2) + (x0 - x2) * (fy - y2)) / den
                val l2 = 1f - l0 - l1
                if (l0 < 0f || l1 < 0f || l2 < 0f) continue
                val z = l0 * rz[ia] + l1 * rz[ib] + l2 * rz[ic]
                val o = py * w + px
                if (z <= zbuf[o]) continue
                zbuf[o] = z
                var nx = l0 * nrm[ia * 3] + l1 * nrm[ib * 3] + l2 * nrm[ic * 3]
                val ny = l0 * nrm[ia * 3 + 1] + l1 * nrm[ib * 3 + 1] + l2 * nrm[ic * 3 + 1]
                var nz = l0 * nrm[ia * 3 + 2] + l1 * nrm[ib * 3 + 2] + l2 * nrm[ic * 3 + 2]
                val vx = nx * c + nz * s; val vz = -nx * s + nz * c            // view space
                val len = sqrt(vx * vx + ny * ny + vz * vz).coerceAtLeast(1e-6f)
                nx = vx / len; nz = vz / len; val nyy = ny / len
                val facing = nz.coerceIn(0f, 1f)
                val rim = (1f - facing).pow(2.2f)                              // Fresnel
                val diff = (-0.30f * nx + 0.55f * nyy + 0.78f * nz).coerceIn(0f, 1f)
                val spec = diff.pow(22f)
                shade[o] = 0.16f + 0.50f * diff + 0.95f * rim + 0.55f * spec
                depthN[o] = (z - minZ) / zr
                cover[o] = 1f
            }
        }
        // glow = blurred coverage
        val g1 = blur(cover, w, h, 10); val g2 = blur(cover, w, h, 28)
        val out = IntArray(w * h)
        val bandY = (top - h * 0.02f).toInt()
        for (y in 0 until h) for (x in 0 until w) {
            val o = y * w + x
            var r = 0f; var g = 0f; var b = 0f
            val glow = max(0f, g1[o] * 0.9f + g2[o] * 0.5f - cover[o])
            r += 0.05f * glow; g += 0.34f * glow; b += 0.95f * glow
            if (cover[o] > 0f) {
                val k = shade[o] * (0.78f + 0.30f * depthN[o])
                r += (0.10f + 0.60f * k * k) * 0.55f; g += (0.30f + 0.85f * k) * 0.62f; b += (0.55f + 0.95f * k) * 0.95f
            }
            // crisp edge where coverage drops
            val e = cover[o] * (1f - min(1f, g1[o] * 1.25f)) * 0f
            if (scanBand) {
                val dy = (y - bandY).toFloat(); val dx = (x - w / 2f) / (w * 0.34f)
                val bnd = exp(-(dy / 2.3f).let { it * it }) * max(0f, 1f - dx * dx).pow(0.6f)
                r += 0.1f * bnd; g += 0.55f * bnd; b += 1.0f * bnd
            }
            out[o] = (0xFF shl 24) or (u8(r + e) shl 16) or (u8(g) shl 8) or u8(b)
        }
        return out
    }

    private fun u8(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    /** Separable box blur (3 passes ~ Gaussian). */
    private fun blur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        var a = src.copyOf(); var b = FloatArray(w * h)
        repeat(3) {
            for (y in 0 until h) {                                   // horizontal
                var sum = 0f; val row = y * w
                for (x in -radius..radius) sum += a[row + x.coerceIn(0, w - 1)]
                for (x in 0 until w) {
                    b[row + x] = sum / (2 * radius + 1)
                    sum += a[row + (x + radius + 1).coerceAtMost(w - 1)] - a[row + (x - radius).coerceAtLeast(0)]
                }
            }
            for (x in 0 until w) {                                   // vertical
                var sum = 0f
                for (y in -radius..radius) sum += b[y.coerceIn(0, h - 1) * w + x]
                for (y in 0 until h) {
                    a[y * w + x] = sum / (2 * radius + 1)
                    sum += b[(y + radius + 1).coerceAtMost(h - 1) * w + x] - b[(y - radius).coerceAtLeast(0) * w + x]
                }
            }
        }
        return a
    }
}
