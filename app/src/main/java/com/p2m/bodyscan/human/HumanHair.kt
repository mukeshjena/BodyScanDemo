package com.p2m.bodyscan.human

import com.p2m.bodyscan.avatar.MeshData
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How much hair volume sits on the skull, in metres (bounded; estimated from the photos' head silhouettes). */
class HairVolume(val top: Float, val side: Float, val back: Float, val front: Float) {
    companion object { val DEFAULT = HairVolume(top = 0.014f, side = 0.011f, back = 0.013f, front = 0.004f) }
}

/**
 * Builds a hair-volume shell: the scalp triangles of the body mesh (above a hairline that depends on the direction —
 * high on the forehead, above the ears at the sides, down to the nape at the back) pushed outwards along the normals
 * by a smooth, bounded thickness that fades to zero at the hairline. The shell reuses the body's UVs, so it shows the
 * same photo-baked texture (the person's real hair colour) and joins the scalp seamlessly.
 * Pure Kotlin, deterministic, JVM-testable. Any problem -> null (the plain scalp is shown, as before).
 */
object HumanHair {
    private const val MAX_THICKNESS = 0.05f
    private const val MIN_THICKNESS = 0.0015f   // keeps the shell off the scalp (no z-fighting) wherever it exists

    private fun smooth(e: Float): Float { val t = e.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

    /** Head-frame data taken from the (centred, posed) body. */
    class Head(val eyeY: Float, val eyeZ: Float, val centreX: Float, val centreZ: Float, val topY: Float)

    /** Estimates the hair volume from the person's photos. Falls back to [HairVolume.DEFAULT] per direction. */
    fun estimate(views: PhotoViews?, head: Head, pos: FloatArray, nVerts: Int): HairVolume {
        val d = HairVolume.DEFAULT
        val front = views?.front ?: return d
        var top = d.top; var side = d.side; var back = d.back
        try {
            // Scale (px per metre) from sole-to-eye: both known in the photo and on the avatar.
            val eyeRow = (front.ly[2] + front.ly[5]) / 2f
            val s = (front.maxY + 1f - eyeRow) / head.eyeY
            if (s > 50f && front.minY > 0) {
                val photoTop = (eyeRow - front.minY) / s
                top = (photoTop - (head.topY - head.eyeY)).coerceIn(0.004f, MAX_THICKNESS)
                // sides: head half-width 5 cm above the eyes, photo vs avatar
                val row = (eyeRow - 0.05f * s).toInt()
                if (row in 0 until front.h) {
                    var cl = -1; var cr = -1
                    for (x in 0 until front.w) if (front.mask[row * front.w + x].toInt() != 0) { if (cl < 0) cl = x; cr = x }
                    // the head is the central blob: stop at the first big gap (shoulders/arms are lower, but be safe)
                    if (cl >= 0 && cr - cl > 8) {
                        val photoHalf = (cr - cl + 1) / 2f / s
                        side = (photoHalf - avatarHalfWidth(pos, nVerts, head, head.eyeY + 0.05f)).coerceIn(0.004f, 0.04f)
                    }
                }
            }
            val sidePhoto = views.side
            if (sidePhoto != null) {
                val eyeRowS = (sidePhoto.ly[2] + sidePhoto.ly[5]) / 2f
                val sS = (sidePhoto.maxY + 1f - eyeRowS) / head.eyeY
                val row = (eyeRowS - 0.05f * sS).toInt()
                if (sS > 50f && row in 0 until sidePhoto.h) {
                    var cl = -1; var cr = -1
                    for (x in 0 until sidePhoto.w) if (sidePhoto.mask[row * sidePhoto.w + x].toInt() != 0) { if (cl < 0) cl = x; cr = x }
                    if (cl >= 0 && cr - cl > 8) {
                        val noseX = sidePhoto.lx[0]
                        val backCol = if (sidePhoto.zSign > 0f) cl.toFloat() else cr.toFloat()
                        val photoDepth = abs(noseX - backCol) / sS
                        back = (photoDepth - avatarBackDepth(pos, nVerts, head, head.eyeY + 0.05f)).coerceIn(0.004f, 0.04f)
                    }
                }
            }
        } catch (_: Throwable) { /* keep defaults */ }
        if (top < 0.007f) { side = min(side, 0.004f); back = min(back, 0.004f) }
        return HairVolume(top, side, back, d.front)
    }

    private fun avatarHalfWidth(pos: FloatArray, n: Int, h: Head, y: Float): Float {
        var m = 0.06f
        for (i in 0 until n) {
            if (abs(pos[i * 3 + 1] - y) < 0.01f && abs(pos[i * 3 + 2] - h.centreZ) < 0.12f) m = max(m, abs(pos[i * 3] - h.centreX))
        }
        return m
    }

    /** Distance from the nose tip (front-most head vertex) to the back of the skull at height [y]. */
    private fun avatarBackDepth(pos: FloatArray, n: Int, h: Head, y: Float): Float {
        var front = -1e9f; var back = 1e9f
        for (i in 0 until n) {
            val py = pos[i * 3 + 1]
            if (py < h.eyeY - 0.06f || py > h.topY) continue
            if (abs(pos[i * 3] - h.centreX) > 0.1f) continue
            front = max(front, pos[i * 3 + 2])
            if (abs(py - y) < 0.01f) back = min(back, pos[i * 3 + 2])
        }
        return if (back > 1e8f) 0.2f else front - back
    }

    /**
     * Returns the shell, or null when there is nothing sensible to build.
     * [pos]/[nrm]: body vertex rows (posed); [uv]/[idx]: the body's UVs and triangles.
     */
    fun build(
        pos: FloatArray, nrm: FloatArray, uv: FloatArray, idx: IntArray, head: Head, vol: HairVolume,
        frontHairlineDy: Float = 0.055f, backHairDropM: Float = 0f,
    ): MeshData? {
        // Buzz-cut scalps look cleaner without an extruded helmet shell.
        if (vol.top < 0.006f && vol.side < 0.006f && vol.back < 0.006f) return null
        val frontThr = max(frontHairlineDy, 0.062f)
        val n = pos.size / 3
        // weld UV-seam duplicates so a vertex gets one thickness (no cracks along seams)
        val root = IntArray(n)
        val keyToRoot = HashMap<Long, Int>(n * 2)
        for (i in 0 until n) {
            fun q(v: Float) = Math.round(v * 20000f).toLong() and 0x1FFFFF
            val key = (q(pos[i * 3]) shl 42) or (q(pos[i * 3 + 1]) shl 21) or q(pos[i * 3 + 2])
            root[i] = keyToRoot.getOrPut(key) { i }
        }
        val drop = min(0.038f, backHairDropM.coerceAtLeast(0f) * 0.25f)
        // hair membership (0..1) per vertex, from direction-dependent hairline height (cranial scalp & nape only; back drape comes cleanly from BACK texture)
        val member = FloatArray(n)
        for (i in 0 until n) {
            if (root[i] != i) continue
            val x = pos[i * 3] - head.centreX; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2] - head.centreZ
            val dy = y - head.eyeY
            val r = sqrt(x * x + z * z)
            if (dy < -0.125f || dy > 0.22f || r > 0.16f) continue
            val cosPhi = if (r < 1e-4f) 0f else z / r
            val wf = max(0f, cosPhi).let { it * it }
            val wb = max(0f, -cosPhi).let { it * it }
            val ws = max(0f, 1f - wf - wb)
            val backLim = -0.068f - drop
            val thr = (wf * frontThr + wb * backLim + ws * 0.020f) / (wf + wb + ws).coerceAtLeast(1e-3f)
            // Wider transition band toward the front/temples so the hairline fades in without a brow shelf.
            var m = smooth((dy - thr) / (0.030f + 0.028f * wf))
            val maxR = 0.112f
            m *= 1f - smooth((r - maxR) / 0.040f)       // never grow hair onto arms or front shoulders
            member[i] = m
        }
        // thickness per welded vertex from the surface direction
        val thick = FloatArray(n)
        val effFront = 0f   // vol.front only contributes past the brow: no brow ridge / lip
        for (i in 0 until n) {
            if (root[i] != i || member[i] <= 0.01f) continue
            val nx = nrm[i * 3]; val ny = nrm[i * 3 + 1]; val nz = nrm[i * 3 + 2]
            val wTop = max(0f, ny); val wSide = abs(nx); val wBack = max(0f, -nz); val wFront = max(0f, nz)
            val sum = (wTop + wSide + wBack + wFront).coerceAtLeast(1e-3f)
            val t = ((wTop * vol.top + wSide * vol.side + wBack * vol.back + wFront * effFront) / sum)
            thick[i] = (t * member[i]).coerceIn(0f, MAX_THICKNESS)
        }
        // smooth thickness over the welded mesh (three Laplacian passes inside the region)
        val nb = HashMap<Int, MutableSet<Int>>()
        var t = 0
        while (t < idx.size) {
            val a = root[idx[t]]; val b = root[idx[t + 1]]; val c = root[idx[t + 2]]; t += 3
            for ((p, q) in listOf(a to b, b to c, c to a)) { nb.getOrPut(p) { HashSet() }.add(q); nb.getOrPut(q) { HashSet() }.add(p) }
        }
        repeat(3) {
            val next = thick.copyOf()
            for (i in 0 until n) {
                if (root[i] != i || member[i] <= 0.01f) continue
                val ns = nb[i] ?: continue
                var s = thick[i]; var c = 1
                for (j in ns) if (member[j] > 0.01f) { s += thick[j]; c++ }
                next[i] = s / c
            }
            System.arraycopy(next, 0, thick, 0, n)
        }
        // shell triangles: any vertex clearly inside the hair region
        val used = IntArray(n) { -1 }
        val outIdx = ArrayList<Int>()
        var count = 0
        t = 0
        while (t < idx.size) {
            val a = idx[t]; val b = idx[t + 1]; val c = idx[t + 2]; t += 3
            if (max(member[root[a]], max(member[root[b]], member[root[c]])) <= 0.05f) continue
            for (v in intArrayOf(a, b, c)) { if (used[v] < 0) used[v] = count++; outIdx.add(used[v]) }
        }
        if (count < 200 || outIdx.size < 600) return null
        val p = FloatArray(count * 3); val u = FloatArray(count * 2)
        val origToOut = IntArray(count)
        for (v in 0 until n) {
            val k = used[v]; if (k < 0) continue
            origToOut[k] = v
            val th = thick[root[v]].let { if (member[root[v]] > 0.02f) max(it, MIN_THICKNESS * smooth(member[root[v]] * 3f)) else 0f }
            p[k * 3] = pos[v * 3] + nrm[v * 3] * th; p[k * 3 + 1] = pos[v * 3 + 1] + nrm[v * 3 + 1] * th; p[k * 3 + 2] = pos[v * 3 + 2] + nrm[v * 3 + 2] * th
            u[k * 2] = uv[v * 2]; u[k * 2 + 1] = uv[v * 2 + 1]
        }
        // Recompute welded smooth normals on the displaced hair shell so thickness transitions have zero hard ridges.
        val outArr = outIdx.toIntArray()
        val nn = FloatArray(count * 3)
        val acc = FloatArray(n * 3)
        var ti = 0
        while (ti < outArr.size) {
            val ia = outArr[ti]; val ib = outArr[ti + 1]; val ic = outArr[ti + 2]; ti += 3
            val ux = p[ib * 3] - p[ia * 3]; val uy = p[ib * 3 + 1] - p[ia * 3 + 1]; val uz = p[ib * 3 + 2] - p[ia * 3 + 2]
            val vx = p[ic * 3] - p[ia * 3]; val vy = p[ic * 3 + 1] - p[ia * 3 + 1]; val vz = p[ic * 3 + 2] - p[ia * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (vi in intArrayOf(ia, ib, ic)) {
                val r = root[origToOut[vi]] * 3
                acc[r] += nx; acc[r + 1] += ny; acc[r + 2] += nz
            }
        }
        for (k in 0 until count) {
            val r = root[origToOut[k]] * 3
            val l = sqrt(acc[r] * acc[r] + acc[r + 1] * acc[r + 1] + acc[r + 2] * acc[r + 2])
            if (l > 1e-9f) {
                nn[k * 3] = acc[r] / l; nn[k * 3 + 1] = acc[r + 1] / l; nn[k * 3 + 2] = acc[r + 2] / l
            } else {
                val v = origToOut[k]
                nn[k * 3] = nrm[v * 3]; nn[k * 3 + 1] = nrm[v * 3 + 1]; nn[k * 3 + 2] = nrm[v * 3 + 2]
            }
        }
        return MeshData(p, nn, outArr, u)
    }
}
