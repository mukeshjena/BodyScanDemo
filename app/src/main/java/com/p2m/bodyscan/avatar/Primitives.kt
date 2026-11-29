package com.p2m.bodyscan.avatar

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One elliptical cross-section of a lofted tube: height [y], semi-axes [rx] (x) and [rz] (z), centre offset [cx], [cz]. */
data class LoftSection(
    val y: Float,
    val rx: Float,
    val rz: Float,
    val cx: Float = 0f,
    val cz: Float = 0f,
)

private class FloatList(initial: Int = 256) {
    var data = FloatArray(initial)
    var size = 0
    fun add(v: Float) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
    fun add3(x: Float, y: Float, z: Float) { add(x); add(y); add(z) }
    fun toArray(): FloatArray = data.copyOf(size)
}

private class IntList(initial: Int = 256) {
    var data = IntArray(initial)
    var size = 0
    fun add(v: Int) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
    fun tri(a: Int, b: Int, c: Int) { add(a); add(b); add(c) }
    fun toArray(): IntArray = data.copyOf(size)
}

/**
 * Lofts elliptical cross-sections (axis = +y) into a smooth closed-or-open surface.
 * Sections with (almost) zero radius collapse into a single pole vertex. Sections are ordered by increasing y
 * (a descending list is reversed). Smooth area-weighted normals, outward CCW triangles, no seam (ring wraps by index).
 */
object LoftedMesh {
    const val POLE_EPS = 1e-6f

    fun build(
        sections: List<LoftSection>,
        segments: Int = 24,
        capBottom: Boolean = false,
        capTop: Boolean = false,
    ): MeshData {
        require(sections.size >= 2) { "need at least two sections" }
        require(segments >= 3) { "need at least three segments" }
        val secs = if (sections.first().y <= sections.last().y) sections else sections.reversed()
        val n = secs.size
        val pos = FloatList()
        val ringStart = IntArray(n)
        val ringIsPole = BooleanArray(n)
        var vc = 0
        for (i in 0 until n) {
            val s = secs[i]
            ringStart[i] = vc
            if (s.rx <= POLE_EPS && s.rz <= POLE_EPS) {
                ringIsPole[i] = true
                pos.add3(s.cx, s.y, s.cz); vc++
            } else {
                for (k in 0 until segments) {
                    val th = (2.0 * PI * k / segments)
                    pos.add3(s.cx + s.rx * cos(th).toFloat(), s.y, s.cz + s.rz * sin(th).toFloat()); vc++
                }
            }
        }
        val idx = IntList()
        for (i in 0 until n - 1) {
            val lo = i
            val up = i + 1
            if (ringIsPole[lo] && ringIsPole[up]) continue
            for (k in 0 until segments) {
                val k1 = (k + 1) % segments
                if (ringIsPole[lo]) {
                    idx.tri(ringStart[lo], ringStart[up] + k, ringStart[up] + k1)
                } else if (ringIsPole[up]) {
                    idx.tri(ringStart[lo] + k, ringStart[up], ringStart[lo] + k1)
                } else {
                    val a = ringStart[lo] + k
                    val b = ringStart[lo] + k1
                    val c = ringStart[up] + k
                    val d = ringStart[up] + k1
                    idx.tri(a, c, b)
                    idx.tri(b, c, d)
                }
            }
        }
        val bodyPositions = pos.toArray()
        val normals = FloatList(bodyPositions.size + 64)
        val smooth = MeshData.smoothNormals(bodyPositions, idx.toArray())
        for (v in smooth) normals.add(v)
        // Flat caps use duplicated vertices so the rim keeps a crisp edge.
        if (capBottom && !ringIsPole[0]) {
            addCap(pos, normals, idx, secs[0], ringStart[0], segments, bottom = true, vc)
            vc += segments + 1
        }
        if (capTop && !ringIsPole[n - 1]) {
            addCap(pos, normals, idx, secs[n - 1], ringStart[n - 1], segments, bottom = false, vc)
            vc += segments + 1
        }
        return MeshData(pos.toArray(), normals.toArray(), idx.toArray())
    }

    private fun addCap(
        pos: FloatList, nrm: FloatList, idx: IntList, s: LoftSection, ringStart: Int, segments: Int,
        bottom: Boolean, base: Int,
    ) {
        val ny = if (bottom) -1f else 1f
        for (k in 0 until segments) {
            val th = (2.0 * PI * k / segments)
            pos.add3(s.cx + s.rx * cos(th).toFloat(), s.y, s.cz + s.rz * sin(th).toFloat())
            nrm.add3(0f, ny, 0f)
        }
        pos.add3(s.cx, s.y, s.cz); nrm.add3(0f, ny, 0f)
        val center = base + segments
        for (k in 0 until segments) {
            val k1 = (k + 1) % segments
            if (bottom) idx.tri(center, base + k, base + k1) else idx.tri(center, base + k1, base + k)
        }
    }
}

/** Ellipsoid centred on the origin. [lowerTaper] narrows the lower half (jaw) 0..0.5. */
object Ellipsoid {
    fun build(
        rx: Float, ry: Float, rz: Float,
        slices: Int = 28, stacks: Int = 18,
        lowerTaper: Float = 0f,
    ): MeshData {
        val sections = ArrayList<LoftSection>(stacks + 1)
        for (j in 0..stacks) {
            val phi = PI * j / stacks
            val c = cos(phi).toFloat()
            val y = -ry * c
            val s = if (j == 0 || j == stacks) 0f else sin(phi).toFloat()
            val taper = if (y < 0f) 1f - lowerTaper * (y / ry) * (y / ry) else 1f
            sections.add(LoftSection(y, rx * s * taper, rz * s * taper))
        }
        return LoftedMesh.build(sections, slices)
    }
}

/**
 * Capsule-like limb segment along -y: top joint at y = 0, bottom joint at y = -[length].
 * Radii taper from [rTop] to [rBottom]; [bulge] adds a muscle belly (fraction of radius). Both ends are rounded.
 */
object Capsule {
    fun build(
        length: Float, rTop: Float, rBottom: Float,
        bulge: Float = 0f, segments: Int = 20, capRings: Int = 6, bodyRings: Int = 5,
    ): MeshData {
        val secs = ArrayList<LoftSection>()
        // bottom hemisphere, pole first
        for (i in 0..capRings) {
            val phi = (PI / 2.0) * i / capRings
            val r = if (i == 0) 0f else rBottom * sin(phi).toFloat()
            secs.add(LoftSection(-length - rBottom * cos(phi).toFloat(), r, r))
        }
        for (k in 1..bodyRings) {
            val t = 1f - k.toFloat() / (bodyRings + 1)           // 1 near bottom ... 0 near top
            val r = (rTop + (rBottom - rTop) * t) * (1f + bulge * sin(PI * t).toFloat())
            secs.add(LoftSection(-length * t, r, r))
        }
        for (i in capRings downTo 0) {
            val phi = (PI / 2.0) * i / capRings
            val r = if (i == 0) 0f else rTop * sin(phi).toFloat()
            secs.add(LoftSection(rTop * cos(phi).toFloat(), r, r))
        }
        // The first section after the hemisphere equals the body start: drop exact duplicates in y.
        val dedup = ArrayList<LoftSection>()
        for (s in secs) if (dedup.isEmpty() || s.y - dedup.last().y > 1e-6f) dedup.add(s)
        return LoftedMesh.build(dedup, segments)
    }
}

/**
 * Part of an ellipsoid shell used as hair: from the top pole down to a cut angle (degrees from +y) that varies
 * between [frontCutDeg] (facing +z, the hairline) and [backCutDeg] (nape).
 */
object HairCap {
    fun build(
        rx: Float, ry: Float, rz: Float,
        slices: Int = 32, stacks: Int = 14,
        frontCutDeg: Float = 58f, backCutDeg: Float = 120f,
    ): MeshData {
        val pos = FloatList()
        val nrm = FloatList()
        pos.add3(0f, ry, 0f); nrm.add3(0f, 1f, 0f)
        for (j in 1..stacks) {
            for (k in 0 until slices) {
                val th = 2.0 * PI * k / slices
                val w = ((1.0 - cos(th)) / 2.0).toFloat()                       // 0 front .. 1 back
                val cut = Math.toRadians((frontCutDeg + (backCutDeg - frontCutDeg) * w).toDouble())
                val phi = cut * j / stacks
                val sp = sin(phi).toFloat()
                val x = rx * sp * sin(th).toFloat()
                val y = ry * cos(phi).toFloat()
                val z = rz * sp * cos(th).toFloat()
                pos.add3(x, y, z)
                nrm.add3(x / (rx * rx), y / (ry * ry), z / (rz * rz))
            }
        }
        val normals = nrm.toArray()
        MeshData.normalizeInPlace(normals)
        val idx = IntList()
        for (k in 0 until slices) {
            val k1 = (k + 1) % slices
            idx.tri(0, 1 + k, 1 + k1)
        }
        for (j in 1 until stacks) {
            val up = 1 + (j - 1) * slices
            val lo = 1 + j * slices
            for (k in 0 until slices) {
                val k1 = (k + 1) % slices
                val a = up + k; val b = up + k1; val c = lo + k; val d = lo + k1
                idx.tri(a, c, b)
                idx.tri(b, c, d)
            }
        }
        return MeshData(pos.toArray(), normals, idx.toArray())
    }
}

/** Flat discs, rings and quads used by the viewer (floor, rim, blob shadow, backdrop). All face +y (or +z for the quad). */
object Flat {
    /** Disc in the XZ plane at height [y], facing +y. UVs map the disc into 0..1. */
    fun disc(radius: Float, y: Float = 0f, segments: Int = 64): MeshData = annulus(0f, radius, y, segments)

    fun annulus(inner: Float, outer: Float, y: Float = 0f, segments: Int = 64): MeshData {
        val hasHole = inner > 1e-6f
        val ring = segments
        val vCount = if (hasHole) ring * 2 else ring + 1
        val pos = FloatArray(vCount * 3)
        val nrm = FloatArray(vCount * 3)
        val uv = FloatArray(vCount * 2)
        for (k in 0 until ring) {
            val th = 2.0 * PI * k / ring
            val c = cos(th).toFloat(); val s = sin(th).toFloat()
            val o = (if (hasHole) ring + k else k)
            pos[o * 3] = outer * c; pos[o * 3 + 1] = y; pos[o * 3 + 2] = outer * s
            uv[o * 2] = 0.5f + 0.5f * c; uv[o * 2 + 1] = 0.5f + 0.5f * s
            if (hasHole) {
                pos[k * 3] = inner * c; pos[k * 3 + 1] = y; pos[k * 3 + 2] = inner * s
                uv[k * 2] = 0.5f + 0.5f * c * inner / outer; uv[k * 2 + 1] = 0.5f + 0.5f * s * inner / outer
            }
        }
        for (i in 0 until vCount) nrm[i * 3 + 1] = 1f
        val idx = IntList()
        if (hasHole) {
            for (k in 0 until ring) {
                val k1 = (k + 1) % ring
                val a = k; val b = k1; val c = ring + k; val d = ring + k1
                // inner a,b ; outer c,d ; CCW seen from +y
                idx.tri(a, d, c)
                idx.tri(a, b, d)
            }
        } else {
            pos[ring * 3 + 1] = y
            uv[ring * 2] = 0.5f; uv[ring * 2 + 1] = 0.5f
            for (k in 0 until ring) idx.tri(ring, (k + 1) % ring, k)
        }
        return MeshData(pos, nrm, idx.toArray(), uv)
    }

    /** Unit quad in the XY plane (z = 0) facing +z, centred, uv (0,0) top-left. */
    fun quadXY(width: Float = 1f, height: Float = 1f): MeshData {
        val hw = width / 2; val hh = height / 2
        val pos = floatArrayOf(-hw, -hh, 0f, hw, -hh, 0f, hw, hh, 0f, -hw, hh, 0f)
        val nrm = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f)
        val uv = floatArrayOf(0f, 1f, 1f, 1f, 1f, 0f, 0f, 0f)
        return MeshData(pos, nrm, intArrayOf(0, 1, 2, 0, 2, 3), uv)
    }
}

/**
 * Elliptical circumference maths (plan section 7). Ramanujan-style approximation
 * C = pi [3(a+b) - sqrt((3a+b)(a+3b))], with b = ratio * a.
 */
object Ellipse {
    fun circumference(a: Float, b: Float): Float {
        val d = sqrt((3.0 * a + b) * (a + 3.0 * b))
        return (PI * (3.0 * (a + b) - d)).toFloat()
    }

    /** Semi-axis a (width direction) of an ellipse with circumference [c] and depth:width ratio [ratio] (= b / a). */
    fun semiWidthFromCircumference(c: Float, ratio: Float): Float {
        val unit = circumference(1f, ratio)
        return c / unit
    }
}
