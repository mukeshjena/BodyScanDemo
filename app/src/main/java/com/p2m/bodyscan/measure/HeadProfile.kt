package com.p2m.bodyscan.measure

import com.p2m.bodyscan.vision.Lm
import kotlin.math.abs
import kotlin.math.max

/**
 * Head silhouette including hair, in metres. [s] is in head heights above the chin (0 = chin, 1 = top of the hair,
 * negative = hair / beard hanging below the chin). [halfW] is the half width seen from the front, [zFront] / [zBack]
 * the distances from the ear line to the front (nose, forehead) and to the back of the head / hair, from the side view.
 */
class HeadProfile(val s: FloatArray, val halfW: FloatArray, val zFront: FloatArray, val zBack: FloatArray) {
    val size get() = s.size
}

internal object HeadProfiler {
    const val N = 22
    const val S_MIN = -0.55f
    const val S_MAX = 1.0f

    private fun sAt(i: Int) = S_MIN + (S_MAX - S_MIN) * i / (N - 1)

    private class Rows(val chinRow: Float, val headPx: Float, val limitRow: Float, val anchorX: Float, val earSpanPx: Float)

    private fun rows(g: FrameGeo): Rows? {
        val ext = g.sil.verticalExtent() ?: return null
        val pxH = (ext.last - ext.first + 1).toFloat()
        val headPx = pxH / 7.5f
        val w = g.sil.width
        val im = g.pose.image
        val anchor = (im[Lm.L_EAR].x + im[Lm.R_EAR].x) / 2f * w
        val earSpan = abs(im[Lm.L_EAR].x - im[Lm.R_EAR].x) * w
        // do not run into the shoulders: stop a little above the shoulder landmarks
        return Rows(ext.first + headPx, headPx, g.rows.shoulderY - 0.15f * headPx, anchor, earSpan)
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun frontHalfWidths(g: FrameGeo): FloatArray {
        val r = rows(g) ?: return FloatArray(N) { Float.NaN }
        val bound = max(1.9f * r.earSpanPx, 0.8f * r.headPx)
        return FloatArray(N) { i ->
            val y = r.chinRow - sAt(i) * r.headPx
            if (y > r.limitRow) return@FloatArray Float.NaN
            val e = RowMeasure.extentAt(g.sil, y, r.anchorX, maxWidthPx = bound)
            if (e == null) Float.NaN else e.widthPx * g.cmPerPx / 200f
        }
    }

    private fun sideExtents(g: FrameGeo): Pair<FloatArray, FloatArray> {
        val front = FloatArray(N) { Float.NaN }
        val back = FloatArray(N) { Float.NaN }
        val r = rows(g) ?: return front to back
        val w = g.sil.width
        val noseX = g.pose.image[Lm.NOSE].x * w
        val forwardIsPlusX = noseX > r.anchorX
        for (i in 0 until N) {
            val y = (r.chinRow - sAt(i) * r.headPx)
            if (y > r.limitRow) continue
            val fz = ArrayList<Float>()
            val bz = ArrayList<Float>()
            for (dy in -1..1) {
                val run = g.sil.runContaining(y.toInt() + dy, r.anchorX.toInt(), max(3, w / 8)) ?: continue
                val fEdge = if (forwardIsPlusX) run.endExclusive.toFloat() else run.start.toFloat()
                val bEdge = if (forwardIsPlusX) run.start.toFloat() else run.endExclusive.toFloat()
                fz += abs(fEdge - r.anchorX) * g.cmPerPx / 100f
                bz += abs(r.anchorX - bEdge) * g.cmPerPx / 100f
            }
            if (fz.size >= 2) { front[i] = Stats.median(fz); back[i] = Stats.median(bz) }
        }
        return front to back
    }

    private fun fill(a: FloatArray): Boolean {
        if (a.count { !it.isNaN() } < a.size * 0.5f) return false
        for (i in a.indices) if (a[i].isNaN()) {
            var l = i - 1; while (l >= 0 && a[l].isNaN()) l--
            var r = i + 1; while (r < a.size && a[r].isNaN()) r++
            a[i] = when {
                l >= 0 && r < a.size -> lerp(a[l], a[r], (i - l).toFloat() / (r - l))
                l >= 0 -> a[l]
                else -> a[r]
            }
        }
        return true
    }

    private fun smooth(a: FloatArray) {
        repeat(2) {
            val c = a.copyOf()
            for (i in 1 until a.size - 1) a[i] = (c[i - 1] + 2f * c[i] + c[i + 1]) / 4f
        }
    }

    private fun medianOf(list: List<FloatArray>): FloatArray =
        FloatArray(N) { i -> Stats.median(list.map { it[i] }.filter { !it.isNaN() }.ifEmpty { listOf(Float.NaN) }) }

    /** Null when the silhouettes do not give a usable head profile (the avatar then keeps its skull + hair cap). */
    fun extract(front: List<FrameGeo>, side: List<FrameGeo>): HeadProfile? {
        if (front.isEmpty() || side.isEmpty()) return null
        val w = medianOf(front.take(4).map { frontHalfWidths(it) })
        if (!fill(w)) return null
        val ext = side.take(3).map { sideExtents(it) }
        val zf = medianOf(ext.map { it.first })
        val zb = medianOf(ext.map { it.second })
        if (!fill(zf) || !fill(zb)) return null
        smooth(w); smooth(zf); smooth(zb)
        return HeadProfile(FloatArray(N) { sAt(it) }, w, zf, zb)
    }
}
