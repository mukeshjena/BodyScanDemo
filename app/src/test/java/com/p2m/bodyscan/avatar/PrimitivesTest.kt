package com.p2m.bodyscan.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

/** Shared helpers for mesh assertions. */
internal object MeshAsserts {
    fun assertUnitNormals(m: MeshData, eps: Float = 1e-3f) {
        for (i in 0 until m.vertexCount) {
            val x = m.normals[i * 3]; val y = m.normals[i * 3 + 1]; val z = m.normals[i * 3 + 2]
            val l = sqrt(x * x + y * y + z * z)
            assertTrue("normal $i not unit: $l", abs(l - 1f) < eps)
        }
    }

    fun assertFinite(m: MeshData) {
        assertTrue(m.positions.all { it.isFinite() })
        assertTrue(m.normals.all { it.isFinite() })
    }

    fun assertIndicesInRange(m: MeshData) {
        assertTrue(m.indices.all { it >= 0 && it < m.vertexCount })
    }

    /** Face normal (from the winding) of triangle t. */
    fun faceNormal(m: MeshData, t: Int): FloatArray {
        val a = m.indices[t * 3]; val b = m.indices[t * 3 + 1]; val c = m.indices[t * 3 + 2]
        val ux = m.positions[b * 3] - m.positions[a * 3]
        val uy = m.positions[b * 3 + 1] - m.positions[a * 3 + 1]
        val uz = m.positions[b * 3 + 2] - m.positions[a * 3 + 2]
        val vx = m.positions[c * 3] - m.positions[a * 3]
        val vy = m.positions[c * 3 + 1] - m.positions[a * 3 + 1]
        val vz = m.positions[c * 3 + 2] - m.positions[a * 3 + 2]
        return floatArrayOf(uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx)
    }

    fun centroid(m: MeshData, t: Int): FloatArray {
        val c = FloatArray(3)
        for (k in 0..2) {
            val v = m.indices[t * 3 + k]
            for (a in 0..2) c[a] += m.positions[v * 3 + a] / 3f
        }
        return c
    }

    /** Every non-degenerate triangle's winding normal must point away from [inside] (function of centroid). */
    fun assertOutward(m: MeshData, outwardOf: (FloatArray) -> FloatArray, minAreaSq: Float = 1e-14f) {
        var checked = 0
        for (t in 0 until m.triangleCount) {
            val n = faceNormal(m, t)
            val area2 = n[0] * n[0] + n[1] * n[1] + n[2] * n[2]
            if (area2 < minAreaSq) continue
            val o = outwardOf(centroid(m, t))
            val d = n[0] * o[0] + n[1] * o[1] + n[2] * o[2]
            assertTrue("triangle $t faces inward (dot=$d)", d > 0f)
            checked++
        }
        assertTrue("no triangles checked", checked > 0)
    }

    /** Vertex normals must agree in direction with the winding normals of their triangles. */
    fun assertNormalsMatchWinding(m: MeshData) {
        for (t in 0 until m.triangleCount) {
            val n = faceNormal(m, t)
            if (n[0] * n[0] + n[1] * n[1] + n[2] * n[2] < 1e-14f) continue
            for (k in 0..2) {
                val v = m.indices[t * 3 + k]
                val d = n[0] * m.normals[v * 3] + n[1] * m.normals[v * 3 + 1] + n[2] * m.normals[v * 3 + 2]
                assertTrue("vertex normal opposes winding at tri $t", d > 0f)
            }
        }
    }

    fun assertMirrorSymmetricX(m: MeshData, eps: Float = 1e-4f) {
        val set = HashSet<Triple<Int, Int, Int>>()
        fun key(x: Float, y: Float, z: Float) = Triple(Math.round(x / eps), Math.round(y / eps), Math.round(z / eps))
        val s = 1f
        for (i in 0 until m.vertexCount) set.add(key(m.positions[i * 3] * s, m.positions[i * 3 + 1], m.positions[i * 3 + 2]))
        for (i in 0 until m.vertexCount) {
            val k = key(-m.positions[i * 3], m.positions[i * 3 + 1], m.positions[i * 3 + 2])
            val found = (-1..1).any { dx -> (-1..1).any { dy -> (-1..1).any { dz ->
                set.contains(Triple(k.first + dx, k.second + dy, k.third + dz)) } } }
            assertTrue("vertex $i has no mirror partner", found)
        }
    }
}

class PrimitivesTest {

    @Test fun ellipsoid_vertexAndTriangleCounts() {
        val m = Ellipsoid.build(1f, 1f, 1f, slices = 12, stacks = 8)
        assertEquals(2 + 7 * 12, m.vertexCount)
        assertEquals(2 * 12 + 6 * 12 * 2, m.triangleCount)
        MeshAsserts.assertIndicesInRange(m)
    }

    @Test fun ellipsoid_boundsMatchRadii() {
        val m = Ellipsoid.build(0.3f, 0.5f, 0.2f, slices = 24, stacks = 16)
        val b = m.bounds()
        assertEquals(-0.3f, b[0], 1e-4f); assertEquals(0.3f, b[3], 1e-4f)
        assertEquals(-0.5f, b[1], 1e-4f); assertEquals(0.5f, b[4], 1e-4f)
        assertEquals(-0.2f, b[2], 1e-4f); assertEquals(0.2f, b[5], 1e-4f)
    }

    @Test fun ellipsoid_normalsUnitAndOutward() {
        val m = Ellipsoid.build(0.3f, 0.5f, 0.2f, slices = 24, stacks = 16)
        MeshAsserts.assertFinite(m)
        MeshAsserts.assertUnitNormals(m)
        MeshAsserts.assertOutward(m, { c -> c })
        MeshAsserts.assertNormalsMatchWinding(m)
        // analytic check at the equator front: normal ~ +z
        var best = -1
        for (i in 0 until m.vertexCount) {
            if (abs(m.positions[i * 3 + 1]) < 1e-3f && m.positions[i * 3 + 2] > 0.19f) best = i
        }
        assertTrue(best >= 0)
        assertEquals(1f, m.normals[best * 3 + 2], 0.02f)
    }

    @Test fun ellipsoid_isMirrorSymmetric() {
        MeshAsserts.assertMirrorSymmetricX(Ellipsoid.build(0.3f, 0.5f, 0.2f, 24, 14, lowerTaper = 0.2f))
    }

    @Test fun ellipsoid_jawTaperNarrowsLowerHalfOnly() {
        val m = Ellipsoid.build(1f, 1f, 1f, 24, 20, lowerTaper = 0.3f)
        var maxLower = 0f; var maxUpper = 0f
        for (i in 0 until m.vertexCount) {
            val y = m.positions[i * 3 + 1]
            val r = abs(m.positions[i * 3])
            if (y < -0.9f) maxLower = maxOf(maxLower, r) else if (y > 0.9f) maxUpper = maxOf(maxUpper, r)
        }
        assertTrue(maxLower < maxUpper + 1e-4f)
    }

    @Test fun capsule_boundsAndWinding() {
        val length = 0.4f; val rt = 0.05f; val rb = 0.03f
        val m = Capsule.build(length, rt, rb, bulge = 0.05f, segments = 24)
        val b = m.bounds()
        assertEquals(-length - rb, b[1], 1e-4f)
        assertEquals(rt, b[4], 1e-4f)
        assertTrue(b[3] <= rt * 1.06f && b[3] >= rt * 0.99f)
        MeshAsserts.assertFinite(m)
        MeshAsserts.assertUnitNormals(m)
        MeshAsserts.assertIndicesInRange(m)
        MeshAsserts.assertOutward(m, { c ->
            val ay = c[1].coerceIn(-length, 0f)
            floatArrayOf(c[0], c[1] - ay, c[2])
        })
        MeshAsserts.assertNormalsMatchWinding(m)
        MeshAsserts.assertMirrorSymmetricX(m)
    }

    @Test fun loft_withFlatCapsHasCapNormalsAndOutwardWinding() {
        val secs = listOf(LoftSection(0f, 0.2f, 0.1f), LoftSection(0.5f, 0.25f, 0.12f), LoftSection(1f, 0.2f, 0.1f))
        val m = LoftedMesh.build(secs, 16, capBottom = true, capTop = true)
        // 3 rings * 16 + 2 * (16 + centre)
        assertEquals(3 * 16 + 2 * 17, m.vertexCount)
        MeshAsserts.assertUnitNormals(m)
        MeshAsserts.assertOutward(m, { c -> floatArrayOf(c[0], c[1] - 0.5f, c[2]) })
        val b = m.bounds()
        assertEquals(0f, b[1], 1e-6f); assertEquals(1f, b[4], 1e-6f)
    }

    @Test fun loft_descendingSectionsAreReordered() {
        val up = LoftedMesh.build(listOf(LoftSection(0f, 0.2f, 0.2f), LoftSection(1f, 0.1f, 0.1f)), 12)
        val down = LoftedMesh.build(listOf(LoftSection(1f, 0.1f, 0.1f), LoftSection(0f, 0.2f, 0.2f)), 12)
        assertTrue(up.positions.contentEquals(down.positions))
        assertTrue(up.indices.contentEquals(down.indices))
    }

    @Test fun loft_centreOffsetsShiftRings() {
        val m = LoftedMesh.build(listOf(LoftSection(0f, 0.1f, 0.1f, cz = 0.3f), LoftSection(1f, 0.1f, 0.1f, cz = 0.3f)), 16)
        val b = m.bounds()
        assertEquals(0.2f, b[2], 1e-4f); assertEquals(0.4f, b[5], 1e-4f)
    }

    @Test fun hairCap_isOpenShellOutwardAndAboveCut() {
        val m = HairCap.build(0.08f, 0.11f, 0.095f, 32, 12, 58f, 120f)
        MeshAsserts.assertFinite(m)
        MeshAsserts.assertUnitNormals(m)
        MeshAsserts.assertIndicesInRange(m)
        MeshAsserts.assertOutward(m, { c -> c })
        val b = m.bounds()
        assertEquals(0.11f, b[4], 1e-4f)
        // lowest point is at the back (nape): y = ry cos(120deg) = -0.5 ry
        assertEquals(0.11f * Math.cos(Math.toRadians(120.0)).toFloat(), b[1], 2e-3f)
        // hairline at the front stays high
        var frontMinY = Float.MAX_VALUE
        for (i in 0 until m.vertexCount) if (m.positions[i * 3 + 2] > 0.07f) frontMinY = minOf(frontMinY, m.positions[i * 3 + 1])
        assertTrue(frontMinY > 0.03f)
    }

    @Test fun flatDiscAnnulusAndQuadFaceUp() {
        val disc = Flat.disc(1f, 0.25f, 32)
        assertEquals(33, disc.vertexCount)
        MeshAsserts.assertOutward(disc, { floatArrayOf(0f, 1f, 0f) })
        val ring = Flat.annulus(0.9f, 1f, 0f, 32)
        assertEquals(64, ring.vertexCount)
        MeshAsserts.assertOutward(ring, { floatArrayOf(0f, 1f, 0f) })
        assertTrue(disc.uvs != null && ring.uvs != null)
        val quad = Flat.quadXY(2f, 1f)
        MeshAsserts.assertOutward(quad, { floatArrayOf(0f, 0f, 1f) })
    }

    @Test fun meshData_mergeOffsetsIndices() {
        val a = Ellipsoid.build(1f, 1f, 1f, 8, 6)
        val b = Ellipsoid.build(1f, 1f, 1f, 8, 6).translated(5f, 0f, 0f)
        val m = MeshData.merge(listOf(a, b))
        assertEquals(a.vertexCount + b.vertexCount, m.vertexCount)
        assertEquals(a.triangleCount + b.triangleCount, m.triangleCount)
        MeshAsserts.assertIndicesInRange(m)
        assertEquals(6f, m.bounds()[3], 1e-4f)
    }

    @Test fun meshData_negativeScaleKeepsOutwardWinding() {
        val m = Capsule.build(0.3f, 0.04f, 0.03f).mirroredX()
        MeshAsserts.assertOutward(m, { c -> floatArrayOf(c[0], c[1] - c[1].coerceIn(-0.3f, 0f), c[2]) })
    }

    @Test fun meshData_rotatedMovesPositionsAndNormals() {
        val m = Ellipsoid.build(0.1f, 0.5f, 0.1f, 16, 10).rotated(Quat.aroundZ(90f))
        val b = m.bounds()
        assertEquals(0.5f, b[3], 1e-3f)       // long axis now along x
        MeshAsserts.assertUnitNormals(m)
        MeshAsserts.assertOutward(m, { c -> c })
    }

    @Test fun ellipse_circumferenceMatchesCircleAndInverts() {
        assertEquals((2 * PI * 0.2).toFloat(), Ellipse.circumference(0.2f, 0.2f), 1e-4f)
        for (ratio in listOf(0.6f, 0.7f, 0.75f, 1f)) {
            val a = Ellipse.semiWidthFromCircumference(0.92f, ratio)
            assertEquals(0.92f, Ellipse.circumference(a, a * ratio), 1e-4f)
        }
        // plausible chest: 92 cm with depth ratio 0.66 -> width about 35 cm
        val a = Ellipse.semiWidthFromCircumference(0.92f, 0.66f)
        assertTrue(a * 2f in 0.30f..0.40f)
    }
}
