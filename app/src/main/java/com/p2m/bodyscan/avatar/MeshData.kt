package com.p2m.bodyscan.avatar

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Minimal immutable 3D vector (pure Kotlin, no android/filament types). */
data class V3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = V3(x * s, y * s, z * s)
    operator fun unaryMinus() = V3(-x, -y, -z)
    fun mirrorX() = V3(-x, y, z)

    companion object {
        val ZERO = V3(0f, 0f, 0f)
    }
}

/** Unit quaternion. */
data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {
    operator fun times(o: Quat) = Quat(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z,
    )

    fun rotate(v: V3): V3 {
        // v' = v + 2w(q x v) + 2 q x (q x v)
        val cx = y * v.z - z * v.y
        val cy = z * v.x - x * v.z
        val cz = x * v.y - y * v.x
        val dx = y * cz - z * cy
        val dy = z * cx - x * cz
        val dz = x * cy - y * cx
        return V3(v.x + 2f * (w * cx + dx), v.y + 2f * (w * cy + dy), v.z + 2f * (w * cz + dz))
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)
        fun aroundX(deg: Float): Quat { val h = Math.toRadians(deg.toDouble()).toFloat() / 2f; return Quat(sin(h), 0f, 0f, cos(h)) }
        fun aroundY(deg: Float): Quat { val h = Math.toRadians(deg.toDouble()).toFloat() / 2f; return Quat(0f, sin(h), 0f, cos(h)) }
        fun aroundZ(deg: Float): Quat { val h = Math.toRadians(deg.toDouble()).toFloat() / 2f; return Quat(0f, 0f, sin(h), cos(h)) }
    }
}

/**
 * Triangle mesh as flat arrays. Triangles are counter-clockwise when seen from outside (Filament front face).
 * [uvs] is optional (2 floats per vertex); consumers substitute zeros when null.
 */
class MeshData(
    val positions: FloatArray,
    val normals: FloatArray,
    val indices: IntArray,
    val uvs: FloatArray? = null,
) {
    init {
        require(positions.size % 3 == 0) { "positions must be xyz triplets" }
        require(normals.size == positions.size) { "one normal per vertex" }
        require(indices.size % 3 == 0) { "indices must be triangles" }
        require(uvs == null || uvs.size == positions.size / 3 * 2) { "one uv pair per vertex" }
    }

    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = indices.size / 3
    val isEmpty: Boolean get() = indices.isEmpty()

    /** [minX, minY, minZ, maxX, maxY, maxZ]. */
    fun bounds(): FloatArray {
        if (vertexCount == 0) return FloatArray(6)
        val b = floatArrayOf(
            Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE,
            -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE,
        )
        for (i in 0 until vertexCount) {
            for (a in 0..2) {
                val v = positions[i * 3 + a]
                if (v < b[a]) b[a] = v
                if (v > b[a + 3]) b[a + 3] = v
            }
        }
        return b
    }

    fun translated(dx: Float, dy: Float, dz: Float): MeshData {
        val p = positions.copyOf()
        for (i in 0 until vertexCount) { p[i * 3] += dx; p[i * 3 + 1] += dy; p[i * 3 + 2] += dz }
        return MeshData(p, normals, indices, uvs)
    }

    fun translated(v: V3) = translated(v.x, v.y, v.z)

    /** Non-uniform scale about the origin; normals use the inverse transpose. Negative scales flip winding. */
    fun scaled(sx: Float, sy: Float, sz: Float): MeshData {
        val p = positions.copyOf()
        val n = normals.copyOf()
        for (i in 0 until vertexCount) {
            p[i * 3] *= sx; p[i * 3 + 1] *= sy; p[i * 3 + 2] *= sz
            var nx = n[i * 3] / sx; var ny = n[i * 3 + 1] / sy; var nz = n[i * 3 + 2] / sz
            val l = sqrt(nx * nx + ny * ny + nz * nz)
            if (l > 1e-12f) { nx /= l; ny /= l; nz /= l }
            n[i * 3] = nx; n[i * 3 + 1] = ny; n[i * 3 + 2] = nz
        }
        val flips = (if (sx < 0) 1 else 0) + (if (sy < 0) 1 else 0) + (if (sz < 0) 1 else 0)
        val idx = if (flips % 2 == 1) flippedWinding(indices) else indices
        return MeshData(p, n, idx, uvs)
    }

    fun rotated(q: Quat): MeshData {
        val p = positions.copyOf()
        val n = normals.copyOf()
        for (i in 0 until vertexCount) {
            val rp = q.rotate(V3(p[i * 3], p[i * 3 + 1], p[i * 3 + 2]))
            val rn = q.rotate(V3(n[i * 3], n[i * 3 + 1], n[i * 3 + 2]))
            p[i * 3] = rp.x; p[i * 3 + 1] = rp.y; p[i * 3 + 2] = rp.z
            n[i * 3] = rn.x; n[i * 3 + 1] = rn.y; n[i * 3 + 2] = rn.z
        }
        return MeshData(p, n, indices, uvs)
    }

    /** Mirror across the YZ plane (x -> -x), keeps triangles outward facing. */
    fun mirroredX(): MeshData = scaled(-1f, 1f, 1f)

    /** Push every vertex outwards along its normal. */
    fun inflated(delta: Float): MeshData {
        val p = positions.copyOf()
        for (i in 0 until vertexCount * 3) p[i] += normals[i] * delta
        return MeshData(p, normals, indices, uvs)
    }

    companion object {
        val EMPTY = MeshData(FloatArray(0), FloatArray(0), IntArray(0))

        fun merge(parts: List<MeshData>): MeshData {
            val list = parts.filter { !it.isEmpty }
            if (list.isEmpty()) return EMPTY
            val vc = list.sumOf { it.vertexCount }
            val ic = list.sumOf { it.indices.size }
            val p = FloatArray(vc * 3)
            val n = FloatArray(vc * 3)
            val idx = IntArray(ic)
            val withUv = list.all { it.uvs != null }
            val uv = if (withUv) FloatArray(vc * 2) else null
            var vo = 0
            var io = 0
            for (m in list) {
                System.arraycopy(m.positions, 0, p, vo * 3, m.positions.size)
                System.arraycopy(m.normals, 0, n, vo * 3, m.normals.size)
                if (uv != null) System.arraycopy(m.uvs!!, 0, uv, vo * 2, m.uvs.size)
                for (i in m.indices.indices) idx[io + i] = m.indices[i] + vo
                vo += m.vertexCount
                io += m.indices.size
            }
            return MeshData(p, n, idx, uv)
        }

        fun flippedWinding(indices: IntArray): IntArray {
            val r = indices.copyOf()
            var i = 0
            while (i + 2 < r.size) { val t = r[i + 1]; r[i + 1] = r[i + 2]; r[i + 2] = t; i += 3 }
            return r
        }

        /** Area-weighted smooth vertex normals from positions and triangle indices. */
        fun smoothNormals(positions: FloatArray, indices: IntArray): FloatArray {
            val n = FloatArray(positions.size)
            var i = 0
            while (i + 2 < indices.size) {
                val a = indices[i]; val b = indices[i + 1]; val c = indices[i + 2]
                val ux = positions[b * 3] - positions[a * 3]
                val uy = positions[b * 3 + 1] - positions[a * 3 + 1]
                val uz = positions[b * 3 + 2] - positions[a * 3 + 2]
                val vx = positions[c * 3] - positions[a * 3]
                val vy = positions[c * 3 + 1] - positions[a * 3 + 1]
                val vz = positions[c * 3 + 2] - positions[a * 3 + 2]
                val nx = uy * vz - uz * vy
                val ny = uz * vx - ux * vz
                val nz = ux * vy - uy * vx
                for (v in intArrayOf(a, b, c)) { n[v * 3] += nx; n[v * 3 + 1] += ny; n[v * 3 + 2] += nz }
                i += 3
            }
            normalizeInPlace(n)
            return n
        }

        fun normalizeInPlace(n: FloatArray, fallback: V3 = V3(0f, 1f, 0f)) {
            for (i in 0 until n.size / 3) {
                val x = n[i * 3]; val y = n[i * 3 + 1]; val z = n[i * 3 + 2]
                val l = sqrt(x * x + y * y + z * z)
                if (l > 1e-12f) { n[i * 3] = x / l; n[i * 3 + 1] = y / l; n[i * 3 + 2] = z / l }
                else { n[i * 3] = fallback.x; n[i * 3 + 1] = fallback.y; n[i * 3 + 2] = fallback.z }
            }
        }

        fun approxEquals(a: Float, b: Float, eps: Float = 1e-4f) = abs(a - b) <= eps
    }
}
