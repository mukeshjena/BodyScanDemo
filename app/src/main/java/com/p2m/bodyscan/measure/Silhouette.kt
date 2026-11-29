package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.VisionFrame
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Binary person silhouette (non-zero = person) in display space, with row-run helpers. Pure Kotlin. */
internal class Silhouette(val width: Int, val height: Int, private val data: ByteArray) {

    /** Half-open horizontal run [start, endExclusive). */
    data class Run(val start: Int, val endExclusive: Int) {
        val length get() = endExclusive - start
    }

    fun isSet(x: Int, y: Int) = x in 0 until width && y in 0 until height && data[y * width + x].toInt() != 0

    fun area(): Int {
        var n = 0
        for (b in data) if (b.toInt() != 0) n++
        return n
    }

    fun rowCount(y: Int): Int {
        var n = 0
        val o = y * width
        for (x in 0 until width) if (data[o + x].toInt() != 0) n++
        return n
    }

    /**
     * Top and bottom person rows: first/last rows that start a stretch of [consecutive] rows each holding at
     * least [minRowPixels] set pixels (rejects speckle). Null if none.
     */
    fun verticalExtent(minRowPixels: Int = 2, consecutive: Int = 3): IntRange? {
        val ok = BooleanArray(height) { rowCount(it) >= minRowPixels }
        fun stretch(y: Int, dir: Int): Boolean {
            for (k in 0 until consecutive) { val yy = y + dir * k; if (yy !in 0 until height || !ok[yy]) return false }
            return true
        }
        var top = -1
        for (y in 0 until height) if (ok[y] && stretch(y, 1)) { top = y; break }
        var bottom = -1
        for (y in height - 1 downTo 0) if (ok[y] && stretch(y, -1)) { bottom = y; break }
        return if (top < 0 || bottom < top) null else top..bottom
    }

    /**
     * Run containing x = [seedX] on row [y]; if that pixel is empty the nearest set pixel within [searchRadius]
     * is used as the seed. Gaps of up to [gapTolerance] empty pixels do not break a run. Null if no seed.
     */
    fun runContaining(y: Int, seedX: Int, searchRadius: Int, gapTolerance: Int = 2): Run? {
        if (y !in 0 until height) return null
        var seed = -1
        for (d in 0..searchRadius) {
            if (isSet(seedX - d, y)) { seed = seedX - d; break }
            if (isSet(seedX + d, y)) { seed = seedX + d; break }
        }
        if (seed < 0) return null
        var l = seed
        var misses = 0
        var x = seed - 1
        while (x >= 0) {
            if (isSet(x, y)) { l = x; misses = 0 } else if (++misses > gapTolerance) break
            x--
        }
        var r = seed
        misses = 0
        x = seed + 1
        while (x < width) {
            if (isSet(x, y)) { r = x; misses = 0 } else if (++misses > gapTolerance) break
            x++
        }
        return Run(l, r + 1)
    }

    /** Longest run on row [y]. */
    fun largestRun(y: Int, gapTolerance: Int = 2): Run? {
        if (y !in 0 until height) return null
        var best: Run? = null
        var x = 0
        while (x < width) {
            if (!isSet(x, y)) { x++; continue }
            val run = runContaining(y, x, 0, gapTolerance)!!
            if (best == null || run.length > best.length) best = run
            x = run.endExclusive + 1
        }
        return best
    }

    companion object {
        fun from(frame: VisionFrame): Silhouette? {
            val m = frame.mask
            if (m != null && m.width > 0 && m.height > 0 && m.mask.size >= m.width * m.height)
                return Silhouette(m.width, m.height, m.mask)
            val c = frame.category
            if (c != null && c.width > 0 && c.height > 0 && c.category.size >= c.width * c.height)
                return Silhouette(c.width, c.height, c.category)
            return null
        }
    }
}

/** Result of a row-extent measurement in pixels. */
internal class Extent(val widthPx: Float, val clamped: Boolean)

internal object RowMeasure {
    private const val BAND = 2

    /**
     * Median horizontal extent over rows y-2..y+2 of the run containing [centreX] (or the largest run when
     * [fallbackLargest] and no pixel is near the centre).
     * [maxWidthPx] limits the extent symmetrically about [centreX] (arm exclusion), [clipLeft]/[clipRight]
     * limit it to a half-plane. Null if no row has a run.
     */
    fun extentAt(
        sil: Silhouette, y: Float, centreX: Float,
        maxWidthPx: Float? = null, clipLeft: Float? = null, clipRight: Float? = null,
        fallbackLargest: Boolean = false,
    ): Extent? {
        val widths = ArrayList<Float>()
        var clampedRows = 0
        val radius = max(3, sil.width / 12)
        val row0 = y.roundToInt()
        for (dy in -BAND..BAND) {
            val row = row0 + dy
            val run = sil.runContaining(row, centreX.roundToInt(), radius)
                ?: (if (fallbackLargest) sil.largestRun(row) else null) ?: continue
            var s = run.start.toFloat()
            var e = run.endExclusive.toFloat()
            if (clipLeft != null) s = max(s, clipLeft)
            if (clipRight != null) e = min(e, clipRight)
            var clamped = false
            if (maxWidthPx != null && e - s > maxWidthPx) {
                s = max(s, centreX - maxWidthPx / 2f)
                e = min(e, centreX + maxWidthPx / 2f)
                clamped = true
            }
            if (e <= s) continue
            widths.add(e - s)
            if (clamped) clampedRows++
        }
        if (widths.size < 2) return null
        return Extent(Stats.median(widths), clampedRows * 2 > widths.size)
    }

    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t.coerceIn(0f, 1f)
    fun near(a: Float, b: Float, tol: Float) = abs(a - b) <= tol
}
