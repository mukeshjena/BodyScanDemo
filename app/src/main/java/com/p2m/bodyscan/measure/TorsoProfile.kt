package com.p2m.bodyscan.measure

import com.p2m.bodyscan.vision.Lm
import kotlin.math.abs
import kotlin.math.max

/**
 * Dense torso shape from the silhouettes, in metres. [s] runs along the torso: 0 = hip joints, 1 = shoulder joints.
 * [halfW] is half the front width (arms excluded by landmark bounds); [zFront]/[zBack] are the distances from the
 * spine axis to the belly/chest and to the back, measured on the side view (or width-ratio estimates without one).
 */
class TorsoProfile(val s: FloatArray, val halfW: FloatArray, val zFront: FloatArray, val zBack: FloatArray) {
    val size get() = s.size

    /** Linear interpolation of (halfW, zFront, zBack) at [at] (clamped to the sampled range). */
    fun at(at: Float): FloatArray {
        val x = at.coerceIn(s.first(), s.last())
        var i = 0
        while (i < s.size - 2 && x > s[i + 1]) i++
        val t = ((x - s[i]) / (s[i + 1] - s[i])).coerceIn(0f, 1f)
        fun l(a: FloatArray) = a[i] + (a[i + 1] - a[i]) * t
        return floatArrayOf(l(halfW), l(zFront), l(zBack))
    }
}

internal object TorsoProfiler {
    const val N = 22
    const val S_MIN = -0.32f
    const val S_MAX = 1.08f

    private fun sAt(i: Int) = S_MIN + (S_MAX - S_MIN) * i / (N - 1)

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** Front half widths per sample (metres), NaN where unmeasurable. */
    private fun frontWidths(g: FrameGeo): FloatArray {
        val r = g.rows
        val hipB = FrameAnalyzer.HIP_WIDTH_BOUND * r.hipDistPx
        val waistB = FrameAnalyzer.WAIST_WIDTH_BOUND * r.shoulderDistPx
        val chestB = FrameAnalyzer.CHEST_WIDTH_BOUND * r.shoulderDistPx
        val shB = 1.12f * r.shoulderDistPx
        return FloatArray(N) { i ->
            val s = sAt(i)
            val y = lerp(r.hipY, r.shoulderY, s)
            val cx = lerp(r.hipMidX, r.shoulderMidX, s)
            val bound = when {
                s <= 0f -> hipB
                s <= 0.45f -> lerp(hipB, waistB, s / 0.45f)
                s <= 0.75f -> lerp(waistB, chestB, (s - 0.45f) / 0.30f)
                else -> lerp(chestB, shB, ((s - 0.75f) / 0.33f).coerceIn(0f, 1f))
            }
            val e = RowMeasure.extentAt(g.sil, y, cx, maxWidthPx = bound)
            if (e == null) Float.NaN else e.widthPx * g.cmPerPx / 200f
        }
    }

    /** Distances (metres) from the spine axis to the front edge and the back edge, per sample. */
    private fun sideDepths(g: FrameGeo): Pair<FloatArray, FloatArray> {
        val r = g.rows
        val w = g.sil.width
        val noseX = g.pose.image[Lm.NOSE].x * w
        val front = FloatArray(N) { Float.NaN }
        val back = FloatArray(N) { Float.NaN }
        for (i in 0 until N) {
            val s = sAt(i)
            val y = lerp(r.hipY, r.shoulderY, s).toInt()
            val cx = lerp(r.hipMidX, r.shoulderMidX, s)
            val fz = ArrayList<Float>()
            val bz = ArrayList<Float>()
            for (dy in -2..2) {
                val run = g.sil.runContaining(y + dy, cx.toInt(), max(3, w / 6)) ?: continue
                val forwardIsPlusX = noseX > cx
                val fEdge = if (forwardIsPlusX) run.endExclusive.toFloat() else run.start.toFloat()
                val bEdge = if (forwardIsPlusX) run.start.toFloat() else run.endExclusive.toFloat()
                fz += abs(fEdge - cx) * g.cmPerPx / 100f
                bz += abs(cx - bEdge) * g.cmPerPx / 100f
            }
            if (fz.size >= 2) {
                front[i] = Stats.median(fz)
                back[i] = Stats.median(bz)
            }
        }
        return front to back
    }

    private fun fill(a: FloatArray): Boolean {
        val ok = a.count { !it.isNaN() }
        if (ok < a.size * 0.6f) return false
        for (i in a.indices) if (a[i].isNaN()) {
            var l = i - 1
            while (l >= 0 && a[l].isNaN()) l--
            var r = i + 1
            while (r < a.size && a[r].isNaN()) r++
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

    /** Null when the silhouettes do not give a usable profile (the avatar then uses its ring model). */
    fun extract(front: List<FrameGeo>, side: List<FrameGeo>): TorsoProfile? {
        if (front.isEmpty()) return null
        val w = medianOf(front.take(4).map { frontWidths(it) })
        if (!fill(w)) return null
        val sideDepth = side.take(3).map { sideDepths(it) }
        if (sideDepth.isEmpty()) return fallback(w)
        val zf = medianOf(sideDepth.map { it.first })
        val zb = medianOf(sideDepth.map { it.second })
        if (!fill(zf) || !fill(zb)) return fallback(w)
        smooth(w); smooth(zf); smooth(zb)
        for (i in 0 until N) {
            zf[i] = zf[i].coerceIn(0.03f, w[i] * 1.6f)
            zb[i] = zb[i].coerceIn(0.03f, w[i] * 1.6f)
        }
        return TorsoProfile(FloatArray(N) { sAt(it) }, w, zf, zb)
    }

    private fun fallback(w: FloatArray): TorsoProfile {
        smooth(w)
        return TorsoProfile(FloatArray(N) { sAt(it) }, w, FloatArray(N) { w[it] * 0.72f }, FloatArray(N) { w[it] * 0.72f })
    }
}
