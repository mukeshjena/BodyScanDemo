package com.p2m.bodyscan.avatar

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** A face mesh fitted onto the skull of the avatar (coordinates in the skull-centred head frame, metres). */
class FittedFace(
    val positions: FloatArray,
    val normals: FloatArray,
    val uvs: FloatArray,
    val indices: IntArray,
)

/**
 * Pure maths that turns a [FaceAsset] mesh (head width = 1, cheek-edge plane at z = 0, +z toward the viewer) into a
 * surface hugging the avatar skull: the low-frequency "dome" of the face mesh is replaced by the skull shape, the
 * high-frequency relief (nose, lips, eye sockets) is kept. The mesh therefore blends into the head at its boundary.
 */
object FaceFit {
    /** Returns null when the asset's arrays are inconsistent (the caller then falls back to the generic face). */
    fun fit(
        vertices: FloatArray, uvs: FloatArray, indices: IntArray,
        head: HeadDims, centerY: Float,
        widthFraction: Float = 0.97f, reliefScale: Float = 1f, lift: Float = 0.02f,
    ): FittedFace? {
        val vc = vertices.size / 3
        if (vc < 3 || vertices.size % 3 != 0 || uvs.size != vc * 2) return null
        if (indices.size < 3 || indices.size % 3 != 0) return null
        if (indices.any { it < 0 || it >= vc }) return null
        if (vertices.any { !it.isFinite() } || uvs.any { !it.isFinite() }) return null

        // Orientation: the face must look toward +z; flip winding when the asset is the other way round.
        val rawN = MeshData.smoothNormals(vertices, indices)
        var sumZ = 0f
        for (i in 0 until vc) sumZ += rawN[i * 3 + 2]
        val idx = if (sumZ < 0f) MeshData.flippedWinding(indices) else indices.copyOf()

        val smoothZ = smoothedZ(vertices, idx, vc)
        val w = head.width * widthFraction
        val pos = FloatArray(vertices.size)
        for (i in 0 until vc) {
            var x = vertices[i * 3] * w
            val y = vertices[i * 3 + 1] * w + centerY
            val relief = maxOf((vertices[i * 3 + 2] - smoothZ[i]) * w * reliefScale, -0.04f * w)   // never bury the rim
            val limit = head.halfWidthAt(y) * 0.985f
            if (x > limit) x = limit else if (x < -limit) x = -limit
            val base = head.surfaceZ(x, y)
            pos[i * 3] = x
            pos[i * 3 + 1] = y
            pos[i * 3 + 2] = base + relief + lift * w
        }
        val normals = MeshData.smoothNormals(pos, idx)
        return FittedFace(pos, normals, uvs.copyOf(), idx)
    }

    /** Jacobi-smoothed z over the mesh adjacency (the dome we replace by the skull). */
    fun smoothedZ(vertices: FloatArray, indices: IntArray, vc: Int, iterations: Int = 48): FloatArray {
        val neighbours = Array(vc) { HashSet<Int>() }
        var i = 0
        while (i + 2 < indices.size) {
            val a = indices[i]; val b = indices[i + 1]; val c = indices[i + 2]
            neighbours[a].add(b); neighbours[a].add(c)
            neighbours[b].add(a); neighbours[b].add(c)
            neighbours[c].add(a); neighbours[c].add(b)
            i += 3
        }
        var cur = FloatArray(vc) { vertices[it * 3 + 2] }
        var next = FloatArray(vc)
        repeat(iterations) {
            for (v in 0 until vc) {
                val nb = neighbours[v]
                if (nb.isEmpty()) { next[v] = cur[v]; continue }
                var s = 0f
                for (n in nb) s += cur[n]
                next[v] = s / nb.size
            }
            val t = cur; cur = next; next = t
        }
        return cur
    }
}

/** Generic minimal face: eyes, brows, nose and mouth as small meshes in the head-joint frame. */
object GenericFace {
    fun parts(head: HeadDims, centerInJoint: V3): List<AvatarPart> {
        val rx = head.rx; val ry = head.ry; val rz = head.rz
        val out = ArrayList<AvatarPart>()
        fun place(m: MeshData, x: Float, y: Float, zOut: Float): MeshData =
            m.translated(centerInJoint.x + x, centerInJoint.y + y, centerInJoint.z + head.surfaceZ(x, y) + zOut)

        for ((side, sx) in listOf("L" to 1f, "R" to -1f)) {
            val ex = sx * rx * 0.42f
            val ey = ry * 0.07f
            val eyeRz = rz * 0.055f
            val white = Ellipsoid.build(rx * 0.17f, ry * 0.080f, eyeRz, 16, 10)
            out += AvatarPart("eye_$side", "head", PartMaterial.EYE_WHITE, place(white, ex, ey, -eyeRz * 0.25f))
            val iris = Ellipsoid.build(rx * 0.085f, rx * 0.085f, rz * 0.02f, 14, 8)
            out += AvatarPart("iris_$side", "head", PartMaterial.IRIS, place(iris, ex, ey, eyeRz * 0.55f))
            val brow = Ellipsoid.build(rx * 0.22f, ry * 0.024f, rz * 0.035f, 14, 8)
                .rotated(Quat.aroundZ(-sx * 7f))
            out += AvatarPart("brow_$side", "head", PartMaterial.BROW, place(brow, ex, ry * 0.27f, rz * 0.004f))
        }
        val nose = Ellipsoid.build(rx * 0.13f, ry * 0.17f, rz * 0.13f, 16, 12)
        out += AvatarPart("nose", "head", PartMaterial.SKIN, place(nose, 0f, -ry * 0.13f, rz * 0.04f))
        val mouth = Ellipsoid.build(rx * 0.25f, ry * 0.034f, rz * 0.035f, 16, 8)
        out += AvatarPart("mouth", "head", PartMaterial.LIPS, place(mouth, 0f, -ry * 0.50f, rz * 0.0f))
        return out
    }
}

/** Debug face for the "load sample face" action: procedural polar mesh plus a painted checker/skin texture. */
object SampleFaceAsset {
    private const val SKIN = 0xFFE3B591.toInt()
    private const val SKIN_ALT = 0xFFDDAA84.toInt()
    private const val EYE_WHITE = 0xFFF6F2EC.toInt()
    private const val IRIS = 0xFF3A2A20.toInt()
    private const val BROW = 0xFF4A3426.toInt()
    private const val LIP = 0xFFB86A67.toInt()

    private const val RINGS = 14
    private const val SPOKES = 36
    private const val HALF_W = 0.5f
    private const val HALF_H = 0.62f

    fun generate(textureSize: Int = 256): FaceAsset {
        val vc = 1 + RINGS * SPOKES
        val pos = FloatArray(vc * 3)
        val uv = FloatArray(vc * 2)
        fun set(i: Int, rho: Float, th: Double) {
            val c = cos(th).toFloat(); val s = sin(th).toFloat()
            val x = HALF_W * rho * c
            val y = HALF_H * rho * s
            val dome = 0.28f * sqrt(1f - rho * rho)
            val nose = 0.11f * exp(-((x * x) / 0.004f + ((y + 0.04f) * (y + 0.04f)) / 0.012f))
            pos[i * 3] = x; pos[i * 3 + 1] = y; pos[i * 3 + 2] = dome + nose
            uv[i * 2] = 0.5f + 0.48f * rho * c
            uv[i * 2 + 1] = 0.5f - 0.48f * rho * s
        }
        set(0, 0f, 0.0)
        for (r in 1..RINGS) for (k in 0 until SPOKES) set(1 + (r - 1) * SPOKES + k, r.toFloat() / RINGS, 2.0 * PI * k / SPOKES)
        val idx = ArrayList<Int>()
        for (k in 0 until SPOKES) { idx += 0; idx += 1 + k; idx += 1 + (k + 1) % SPOKES }
        for (r in 1 until RINGS) {
            val a0 = 1 + (r - 1) * SPOKES
            val b0 = 1 + r * SPOKES
            for (k in 0 until SPOKES) {
                val k1 = (k + 1) % SPOKES
                idx += a0 + k; idx += b0 + k; idx += b0 + k1
                idx += a0 + k; idx += b0 + k1; idx += a0 + k1
            }
        }
        return FaceAsset(textureSize, paint(textureSize), pos, uv, idx.toIntArray())
    }

    private fun paint(n: Int): IntArray {
        val px = IntArray(n * n)
        for (py in 0 until n) for (pxI in 0 until n) {
            val u = (pxI + 0.5f) / n; val v = (py + 0.5f) / n
            val xn = (u - 0.5f) / 0.48f          // -1..1 across the face disc
            val yn = (0.5f - v) / 0.48f
            val rho = sqrt(xn * xn + yn * yn)
            val cell = ((pxI / (n / 16)) + (py / (n / 16))) % 2 == 0
            var c = if (cell) SKIN else SKIN_ALT
            // eyes
            for (sx in floatArrayOf(-1f, 1f)) {
                val ex = (xn - sx * 0.42f) / 0.2f; val ey = (yn - 0.14f) / 0.085f
                if (ex * ex + ey * ey < 1f) {
                    c = EYE_WHITE
                    val ix = (xn - sx * 0.42f) / 0.085f; val iy = (yn - 0.14f) / 0.085f
                    if (ix * ix + iy * iy < 1f) c = IRIS
                }
                val bx = (xn - sx * 0.42f) / 0.24f; val by = (yn - 0.34f) / 0.035f
                if (bx * bx + by * by < 1f) c = BROW
            }
            val mx = xn / 0.26f; val my = (yn + 0.52f) / 0.05f
            if (mx * mx + my * my < 1f) c = LIP
            val nx = xn / 0.04f; val ny = (yn + 0.14f) / 0.03f
            if (nx * nx + ny * ny < 1f && Math.abs(xn) > 0.01f) c = SKIN_ALT
            // alpha: opaque in the middle, feathered to 0 at the mesh boundary
            val a = when {
                rho >= 1f -> 0
                rho > 0.82f -> (255f * (1f - (rho - 0.82f) / 0.18f)).toInt().coerceIn(0, 255)
                else -> 255
            }
            px[py * n + pxI] = (a shl 24) or (c and 0x00FFFFFF)
        }
        return px
    }
}
