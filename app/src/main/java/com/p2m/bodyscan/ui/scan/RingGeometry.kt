package com.p2m.bodyscan.ui.scan

import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.PoseFrame
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Body silhouette summary in normalised display coordinates (0..1 of the analysis frame, y down).
 * [widths] are evenly spaced samples from [topY] to [bottomY]; each is the body width as a fraction of frame width.
 */
class BodyExtent(val topY: Float, val bottomY: Float, val centerX: Float, val widths: FloatArray) {
    fun widthAt(y: Float): Float {
        if (widths.isEmpty()) return 0f
        if (widths.size == 1 || bottomY <= topY) return widths[0]
        val f = ((y - topY) / (bottomY - topY)).coerceIn(0f, 1f) * (widths.size - 1)
        val i = f.toInt().coerceAtMost(widths.size - 2)
        val t = f - i
        return widths[i] * (1 - t) + widths[i + 1] * t
    }

    fun lerp(other: BodyExtent, k: Float): BodyExtent {
        if (other.widths.size != widths.size) return other
        return BodyExtent(
            topY + (other.topY - topY) * k, bottomY + (other.bottomY - bottomY) * k,
            centerX + (other.centerX - centerX) * k,
            FloatArray(widths.size) { widths[it] + (other.widths[it] - widths[it]) * k },
        )
    }

    companion object {
        const val SAMPLES = 32
        val DEFAULT = BodyExtent(0.1f, 0.9f, 0.5f, FloatArray(SAMPLES) { 0.3f })

        /** Row-wise span of the person mask. Returns null if the mask has (almost) no person. */
        fun fromMask(mask: PersonMask, minRows: Int = 8): BodyExtent? {
            val w = mask.width
            val h = mask.height
            if (w <= 0 || h <= 0 || mask.mask.size < w * h) return null
            val rowWidth = FloatArray(h)
            val rowCenter = FloatArray(h)
            var first = -1
            var last = -1
            for (y in 0 until h) {
                var lo = -1
                var hi = -1
                val base = y * w
                for (x in 0 until w) if (mask.mask[base + x].toInt() != 0) { if (lo < 0) lo = x; hi = x }
                if (lo >= 0 && hi - lo >= 1) {
                    rowWidth[y] = (hi - lo + 1).toFloat() / w
                    rowCenter[y] = (lo + hi + 1) / 2f / w
                    if (first < 0) first = y
                    last = y
                }
            }
            if (first < 0 || last - first + 1 < minRows) return null
            val widths = FloatArray(SAMPLES) { i ->
                val y0 = first + ((last - first) * i / (SAMPLES - 1f)).toInt()
                // small vertical median-ish smoothing: average of neighbours
                val a = rowWidth[max(first, y0 - 1)]; val b = rowWidth[y0]; val c = rowWidth[min(last, y0 + 1)]
                (a + b + c) / 3f
            }
            var cx = 0f; var n = 0
            for (y in first..last) if (rowWidth[y] > 0f) { cx += rowCenter[y]; n++ }
            return BodyExtent(first.toFloat() / h, (last + 1f) / h, cx / n, widths)
        }

        /** Landmark based fallback when no mask is available. */
        fun fromPose(pose: PoseFrame): BodyExtent? {
            if (!pose.hasPerson) return null
            val lm = pose.image
            val nose = lm[Lm.NOSE]
            val ankleY = max(max(lm[Lm.L_ANKLE].y, lm[Lm.R_ANKLE].y), max(lm[Lm.L_FOOT].y, lm[Lm.R_FOOT].y))
            val bottom = ankleY
            val top = nose.y - (bottom - nose.y) * 0.14f
            if (bottom - top < 0.1f) return null
            fun span(a: Int, b: Int) = abs(lm[a].x - lm[b].x)
            val cx = (lm[Lm.L_SHOULDER].x + lm[Lm.R_SHOULDER].x + lm[Lm.L_HIP].x + lm[Lm.R_HIP].x) / 4f
            val shoulderW = max(span(Lm.L_SHOULDER, Lm.R_SHOULDER) * 1.25f, 0.12f)
            val hipW = max(span(Lm.L_HIP, Lm.R_HIP) * 1.5f, 0.1f)
            val kneeW = max(span(Lm.L_KNEE, Lm.R_KNEE) + 0.06f, 0.1f)
            val ankleW = max(span(Lm.L_ANKLE, Lm.R_ANKLE) + 0.05f, 0.08f)
            val headW = max(span(Lm.L_EAR, Lm.R_EAR) * 1.6f, 0.08f)
            val sy = (lm[Lm.L_SHOULDER].y + lm[Lm.R_SHOULDER].y) / 2f
            val hy = (lm[Lm.L_HIP].y + lm[Lm.R_HIP].y) / 2f
            val ky = (lm[Lm.L_KNEE].y + lm[Lm.R_KNEE].y) / 2f
            val keys = listOf(top to headW, nose.y to headW, sy to shoulderW, hy to hipW, ky to kneeW, bottom to ankleW)
                .sortedBy { it.first }
            val widths = FloatArray(SAMPLES) { i ->
                val y = top + (bottom - top) * i / (SAMPLES - 1f)
                piecewise(keys, y)
            }
            return BodyExtent(top, bottom, cx, widths)
        }

        private fun piecewise(keys: List<Pair<Float, Float>>, y: Float): Float {
            if (y <= keys.first().first) return keys.first().second
            for (i in 1 until keys.size) {
                val (y1, w1) = keys[i]
                val (y0, w0) = keys[i - 1]
                if (y <= y1) return if (y1 - y0 < 1e-6f) w1 else w0 + (w1 - w0) * (y - y0) / (y1 - y0)
            }
            return keys.last().second
        }
    }
}

/** One ellipse in normalised frame coordinates. [alpha] 1 = the live ring, <1 = ghost trail. */
data class RingEllipse(val cx: Float, val cy: Float, val rx: Float, val ry: Float, val alpha: Float)

/** Pure geometry of the scanning ring (plan section 9). */
object RingGeometry {
    const val WIDTH_FACTOR = 1.25f
    const val MARGIN = 0.03f          // extra full width, fraction of frame width
    const val MIN_WIDTH = 0.12f
    const val SQUISH = 0.16f          // vertical radius / horizontal radius (perspective), in pixels

    /** Height fraction 0 = feet, 1 = head, triangle wave feet->head->feet with ease-in-out. */
    fun sweepFraction(timeMs: Long, sweepMillis: Int): Float {
        val period = max(1, sweepMillis).toLong()
        val u = ((timeMs % period) + period) % period / period.toFloat()
        val tri = if (u < 0.5f) u * 2f else (1f - u) * 2f
        return tri * tri * (3f - 2f * tri)
    }

    /**
     * @param aspect frame width / frame height, to keep the ellipse squish correct in pixels.
     * @return the live ring first, then [ghosts] trailing rings (older sweep positions, fading).
     */
    fun compute(
        extent: BodyExtent,
        aspect: Float,
        timeMs: Long,
        sweepMillis: Int,
        ghosts: Int = 3,
        ghostLagMs: Long = 90,
    ): List<RingEllipse> {
        val out = ArrayList<RingEllipse>(ghosts + 1)
        for (g in 0..ghosts) {
            val frac = sweepFraction(timeMs - g * ghostLagMs, sweepMillis)
            val y = extent.bottomY + (extent.topY - extent.bottomY) * frac
            val fullWidth = max(extent.widthAt(y) * WIDTH_FACTOR + MARGIN, MIN_WIDTH)
            val rx = fullWidth / 2f
            val ry = rx * SQUISH * aspect
            val alpha = if (g == 0) 1f else 0.45f * (1f - (g - 1f) / ghosts.coerceAtLeast(1))
            out += RingEllipse(extent.centerX, y, rx, ry, alpha)
        }
        return out
    }
}
