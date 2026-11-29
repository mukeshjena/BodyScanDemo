package com.p2m.bodyscan.face

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Pure geometry / image statistics used by the quality gate. No android.* imports. */
object FaceMath {

    /**
     * Head pose from landmark geometry. Axes in pixel space: x = right-edge to left-edge cheek line,
     * y = forehead to chin line. Yaw = rotation of the x axis into depth, pitch = of the y axis, roll = in-plane.
     * Only magnitudes matter to the gate; the canonical model has ~0.7 deg inherent pitch (negligible).
     */
    fun headPose(lm: FaceLandmarks, w: Int, h: Int): HeadPose {
        fun px(i: Int, k: Int) = when (k) { 0 -> lm.x(i) * w; 1 -> lm.y(i) * h; else -> lm.z(i) * w }
        val xx = px(FaceIdx.LEFT_EDGE, 0) - px(FaceIdx.RIGHT_EDGE, 0)
        val xy = px(FaceIdx.LEFT_EDGE, 1) - px(FaceIdx.RIGHT_EDGE, 1)
        val xz = px(FaceIdx.LEFT_EDGE, 2) - px(FaceIdx.RIGHT_EDGE, 2)
        val yy = px(FaceIdx.CHIN, 1) - px(FaceIdx.FOREHEAD_TOP, 1)
        val yz = px(FaceIdx.CHIN, 2) - px(FaceIdx.FOREHEAD_TOP, 2)
        val yaw = Math.toDegrees(atan2(xz.toDouble(), xx.toDouble())).toFloat()
        val pitch = Math.toDegrees(atan2(yz.toDouble(), yy.toDouble())).toFloat()
        val roll = Math.toDegrees(atan2(xy.toDouble(), xx.toDouble())).toFloat()
        return HeadPose(yaw, pitch, roll)
    }

    fun faceWidthPx(lm: FaceLandmarks, w: Int, h: Int): Float =
        hypot(
            (lm.x(FaceIdx.LEFT_EDGE) - lm.x(FaceIdx.RIGHT_EDGE)) * w,
            (lm.y(FaceIdx.LEFT_EDGE) - lm.y(FaceIdx.RIGHT_EDGE)) * h,
        )

    /** Bounding box (minX, minY, maxX, maxY) in pixels of the first 468 landmarks. */
    fun boundsPx(lm: FaceLandmarks, w: Int, h: Int): FloatArray {
        var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (i in 0 until min(lm.count, FaceIdx.MESH_VERTEX_COUNT)) {
            x0 = min(x0, lm.x(i) * w); x1 = max(x1, lm.x(i) * w)
            y0 = min(y0, lm.y(i) * h); y1 = max(y1, lm.y(i) * h)
        }
        return floatArrayOf(x0, y0, x1, y1)
    }

    /** True when every mesh landmark lies inside the frame with [margin] (fraction of the frame) to spare. */
    fun fullyInside(lm: FaceLandmarks, margin: Float = 0.01f): Boolean {
        for (i in 0 until min(lm.count, FaceIdx.MESH_VERTEX_COUNT)) {
            if (lm.x(i) < margin || lm.x(i) > 1f - margin || lm.y(i) < margin || lm.y(i) > 1f - margin) return false
        }
        return true
    }

    fun luma(argb: Int): Float {
        val r = (argb shr 16) and 0xFF; val g = (argb shr 8) and 0xFF; val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    /** Luma grid of a pixel rectangle resampled (bilinear) to [outW] columns, aspect kept. Returns (grid, height). */
    fun cropLuma(argb: IntArray, w: Int, h: Int, x0: Float, y0: Float, x1: Float, y1: Float, outW: Int): Pair<FloatArray, Int> {
        val cw = max(1f, x1 - x0); val ch = max(1f, y1 - y0)
        val outH = max(3, (outW * ch / cw).toInt())
        val out = FloatArray(outW * outH)
        for (j in 0 until outH) {
            val sy = y0 + (j + 0.5f) * ch / outH - 0.5f
            for (i in 0 until outW) {
                val sx = x0 + (i + 0.5f) * cw / outW - 0.5f
                out[j * outW + i] = sampleLuma(argb, w, h, sx, sy)
            }
        }
        return out to outH
    }

    private fun sampleLuma(argb: IntArray, w: Int, h: Int, x: Float, y: Float): Float {
        val xf = x.coerceIn(0f, (w - 1).toFloat()); val yf = y.coerceIn(0f, (h - 1).toFloat())
        val xi = floor(xf).toInt(); val yi = floor(yf).toInt()
        val xj = min(xi + 1, w - 1); val yj = min(yi + 1, h - 1)
        val fx = xf - xi; val fy = yf - yi
        val a = luma(argb[yi * w + xi]); val b = luma(argb[yi * w + xj])
        val c = luma(argb[yj * w + xi]); val d = luma(argb[yj * w + xj])
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
    }

    /** Variance of the 4-neighbour Laplacian over the interior of a luma grid (classic focus measure). */
    fun laplacianVariance(luma: FloatArray, w: Int, h: Int): Double {
        if (w < 3 || h < 3) return 0.0
        var sum = 0.0; var sumSq = 0.0; var n = 0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val l = (luma[i - 1] + luma[i + 1] + luma[i - w] + luma[i + w] - 4f * luma[i]).toDouble()
            sum += l; sumSq += l * l; n++
        }
        val mean = sum / n
        return sumSq / n - mean * mean
    }

    /** Mean luma of a square patch (half-size [r] px) centred on (cx, cy); clipped to the image. */
    fun patchMeanLuma(argb: IntArray, w: Int, h: Int, cx: Float, cy: Float, r: Int): Float {
        val x0 = max(0, (cx - r).toInt()); val x1 = min(w - 1, (cx + r).toInt())
        val y0 = max(0, (cy - r).toInt()); val y1 = min(h - 1, (cy + r).toInt())
        var s = 0.0; var n = 0
        for (y in y0..y1) for (x in x0..x1) { s += luma(argb[y * w + x]); n++ }
        return if (n == 0) 0f else (s / n).toFloat()
    }

    /** max/min of mean luma at the two cheek landmarks (>= 1). */
    fun cheekBrightnessRatio(argb: IntArray, w: Int, h: Int, lm: FaceLandmarks): Float {
        val faceW = faceWidthPx(lm, w, h)
        val r = max(2, (faceW * 0.05f).toInt())
        val a = patchMeanLuma(argb, w, h, lm.x(FaceIdx.RIGHT_CHEEK) * w, lm.y(FaceIdx.RIGHT_CHEEK) * h, r)
        val b = patchMeanLuma(argb, w, h, lm.x(FaceIdx.LEFT_CHEEK) * w, lm.y(FaceIdx.LEFT_CHEEK) * h, r)
        val lo = max(1f, min(a, b)); val hi = max(a, b)
        return hi / lo
    }

    /** Fraction of luma samples that are blown out (>= 250) or crushed (<= 5). */
    fun clippedFraction(luma: FloatArray): Float {
        if (luma.isEmpty()) return 0f
        var c = 0
        for (v in luma) if (v >= 250f || v <= 5f) c++
        return c.toFloat() / luma.size
    }

    fun maxAbsAngle(p: HeadPose): Float = max(abs(p.yawDeg), max(abs(p.pitchDeg), abs(p.rollDeg)))
}
