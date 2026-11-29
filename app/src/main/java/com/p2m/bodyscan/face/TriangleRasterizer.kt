package com.p2m.bodyscan.face

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Pure software texture warper: inverse-maps every destination pixel of each triangle into the source image. */
object TriangleRasterizer {

    /**
     * For each triangle (vertex indices into [srcXY]/[dstXY], xy pairs in pixels) fill the destination pixels it
     * covers with bilinear samples of the source at the barycentric-matching position. Covered pixels get alpha 255;
     * untouched destination pixels are left as they were. A tiny negative barycentric tolerance closes cracks
     * between neighbouring triangles.
     */
    fun warp(
        src: IntArray, srcW: Int, srcH: Int,
        dst: IntArray, dstW: Int, dstH: Int,
        srcXY: FloatArray, dstXY: FloatArray, triangles: IntArray,
    ) {
        val eps = -0.002f
        var t = 0
        while (t + 2 < triangles.size) {
            val i0 = triangles[t]; val i1 = triangles[t + 1]; val i2 = triangles[t + 2]
            t += 3
            val x0 = dstXY[2 * i0]; val y0 = dstXY[2 * i0 + 1]
            val x1 = dstXY[2 * i1]; val y1 = dstXY[2 * i1 + 1]
            val x2 = dstXY[2 * i2]; val y2 = dstXY[2 * i2 + 1]
            val det = (y1 - y2) * (x0 - x2) + (x2 - x1) * (y0 - y2)
            if (det > -1e-6f && det < 1e-6f) continue
            val inv = 1f / det
            val minX = max(0, floor(min(x0, min(x1, x2))).toInt())
            val maxX = min(dstW - 1, floor(max(x0, max(x1, x2))).toInt() + 1)
            val minY = max(0, floor(min(y0, min(y1, y2))).toInt())
            val maxY = min(dstH - 1, floor(max(y0, max(y1, y2))).toInt() + 1)
            val sx0 = srcXY[2 * i0]; val sy0 = srcXY[2 * i0 + 1]
            val sx1 = srcXY[2 * i1]; val sy1 = srcXY[2 * i1 + 1]
            val sx2 = srcXY[2 * i2]; val sy2 = srcXY[2 * i2 + 1]
            for (y in minY..maxY) {
                val py = y + 0.5f
                for (x in minX..maxX) {
                    val px = x + 0.5f
                    val l0 = ((y1 - y2) * (px - x2) + (x2 - x1) * (py - y2)) * inv
                    val l1 = ((y2 - y0) * (px - x2) + (x0 - x2) * (py - y2)) * inv
                    val l2 = 1f - l0 - l1
                    if (l0 < eps || l1 < eps || l2 < eps) continue
                    val sx = l0 * sx0 + l1 * sx1 + l2 * sx2
                    val sy = l0 * sy0 + l1 * sy1 + l2 * sy2
                    dst[y * dstW + x] = bilinear(src, srcW, srcH, sx - 0.5f, sy - 0.5f)
                }
            }
        }
    }

    /** Bilinear sample with edge clamping; returns opaque ARGB. */
    fun bilinear(src: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val xf = x.coerceIn(0f, (w - 1).toFloat()); val yf = y.coerceIn(0f, (h - 1).toFloat())
        val xi = xf.toInt(); val yi = yf.toInt()
        val xj = min(xi + 1, w - 1); val yj = min(yi + 1, h - 1)
        val fx = xf - xi; val fy = yf - yi
        val a = src[yi * w + xi]; val b = src[yi * w + xj]; val c = src[yj * w + xi]; val d = src[yj * w + xj]
        var out = 0xFF shl 24
        for (shift in intArrayOf(16, 8, 0)) {
            val va = (a shr shift) and 0xFF; val vb = (b shr shift) and 0xFF
            val vc = (c shr shift) and 0xFF; val vd = (d shr shift) and 0xFF
            val v = (va * (1 - fx) + vb * fx) * (1 - fy) + (vc * (1 - fx) + vd * fx) * fy
            out = out or (v.toInt().coerceIn(0, 255) shl shift)
        }
        return out
    }

    /**
     * Soft alpha edge: pixels with alpha 0 are "outside"; alpha of covered pixels ramps from 0 at the boundary to
     * 255 at [featherPx] inside (smoothstep). Colour channels are kept. Uses a two-pass chamfer distance transform.
     */
    fun feather(argb: IntArray, w: Int, h: Int, featherPx: Float) {
        if (featherPx <= 0f) return
        val big = 1e6f
        val d = FloatArray(w * h) { if ((argb[it] ushr 24) == 0) 0f else big }
        val diag = 1.41421356f
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (d[i] == 0f) continue
            var v = d[i]
            if (x > 0) v = min(v, d[i - 1] + 1f)
            if (y > 0) {
                v = min(v, d[i - w] + 1f)
                if (x > 0) v = min(v, d[i - w - 1] + diag)
                if (x < w - 1) v = min(v, d[i - w + 1] + diag)
            }
            d[i] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            if (d[i] == 0f) continue
            var v = d[i]
            if (x < w - 1) v = min(v, d[i + 1] + 1f)
            if (y < h - 1) {
                v = min(v, d[i + w] + 1f)
                if (x < w - 1) v = min(v, d[i + w + 1] + diag)
                if (x > 0) v = min(v, d[i + w - 1] + diag)
            }
            d[i] = v
        }
        for (i in 0 until w * h) {
            if (d[i] == 0f) continue
            val t = (d[i] / featherPx).coerceIn(0f, 1f)
            val a = (t * t * (3f - 2f * t) * 255f).toInt().coerceIn(0, 255)
            argb[i] = (a shl 24) or (argb[i] and 0x00FFFFFF)
        }
    }
}
