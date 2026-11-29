package com.p2m.bodyscan.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AvatarGeometryTest {

    private val defaults = AvatarParams()

    /** Bounds of all parts after the A-pose has been applied (forward kinematics from the layout). */
    private fun posedBounds(l: AvatarLayout, parts: List<AvatarPart>, filter: (AvatarPart) -> Boolean = { true }): FloatArray {
        val b = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        for (p in parts.filter(filter)) {
            val q = l.posedRotation(p.joint)
            val origin = l.posedWorld(p.joint)
            val m = p.mesh
            for (i in 0 until m.vertexCount) {
                val w = origin + q.rotate(V3(m.positions[i * 3], m.positions[i * 3 + 1], m.positions[i * 3 + 2]))
                b[0] = minOf(b[0], w.x); b[1] = minOf(b[1], w.y); b[2] = minOf(b[2], w.z)
                b[3] = maxOf(b[3], w.x); b[4] = maxOf(b[4], w.y); b[5] = maxOf(b[5], w.z)
            }
        }
        return b
    }

    @Test fun headIsAboutAnEighthOfHeightAndTopMatchesHeight() {
        val l = AvatarGeometry.layout(defaults)
        assertEquals(1.70f, l.heightM, 1e-5f)
        assertEquals(l.heightM / 7.5f, l.head.ry * 2f, 1e-5f)
        assertEquals(l.heightM, l.headCenter.y + l.head.ry, 1e-4f)
    }

    @Test fun chestWaistHipCircumferencesFollowParams() {
        val l = AvatarGeometry.layout(defaults.copy(massFactor = 1f))
        assertEquals(0.92f, Ellipse.circumference(l.chestRadiusX, l.chestRadiusZ), 1e-3f)
        assertEquals(0.78f, Ellipse.circumference(l.waistRadiusX, l.waistRadiusZ), 1e-3f)
        assertEquals(0.94f, Ellipse.circumference(l.hipRadiusX, l.hipRadiusZ), 1e-3f)
        assertEquals(AvatarGeometry.CHEST_RATIO, l.chestRadiusZ / l.chestRadiusX, 1e-4f)
    }

    @Test fun widerParamsMakeWiderBody() {
        val a = AvatarGeometry.layout(defaults.copy(chestCm = 90f, waistCm = 75f, hipCm = 90f))
        val b = AvatarGeometry.layout(defaults.copy(chestCm = 120f, waistCm = 110f, hipCm = 120f))
        assertTrue(b.chestRadiusX > a.chestRadiusX * 1.2f)
        assertTrue(b.waistRadiusX > a.waistRadiusX * 1.3f)
        assertTrue(b.hipRadiusX > a.hipRadiusX * 1.2f)
    }

    @Test fun massFactorWidensBody() {
        val slim = AvatarGeometry.layout(defaults.copy(massFactor = 0.8f))
        val heavy = AvatarGeometry.layout(defaults.copy(massFactor = 1.3f))
        assertTrue(heavy.chestRadiusX > slim.chestRadiusX)
        assertTrue(heavy.thighRTop > slim.thighRTop)
        assertTrue(heavy.upperArmRTop > slim.upperArmRTop)
    }

    @Test fun heightScalesEverythingVertically() {
        val short = AvatarGeometry.layout(defaults.copy(heightCm = 150f))
        val tall = AvatarGeometry.layout(defaults.copy(heightCm = 195f))
        assertEquals(1.5f, short.heightM, 1e-5f); assertEquals(1.95f, tall.heightM, 1e-5f)
        assertTrue(tall.crotchY > short.crotchY * 1.2f)
        assertTrue(tall.head.ry > short.head.ry)
    }

    @Test fun shoulderWidthDrivesArmAttachment() {
        val narrow = AvatarGeometry.layout(defaults.copy(shoulderWidthCm = 36f))
        val wide = AvatarGeometry.layout(defaults.copy(shoulderWidthCm = 52f))
        assertTrue(wide.worldOf("shoulder_L").x > narrow.worldOf("shoulder_L").x + 0.05f)
    }

    @Test fun legAndArmLengthParamsChangeSegments() {
        val a = AvatarGeometry.layout(defaults.copy(armLengthCm = 50f, legLengthCm = 70f))
        val b = AvatarGeometry.layout(defaults.copy(armLengthCm = 64f, legLengthCm = 90f))
        assertTrue(b.upperArmLen + b.foreArmLen > a.upperArmLen + a.foreArmLen + 0.1f)
        assertTrue(b.crotchY > a.crotchY + 0.05f)
        assertEquals(1.70f, a.heightM, 1e-5f); assertEquals(1.70f, b.heightM, 1e-5f)
    }

    @Test fun jointsAreLeftRightSymmetricInRestAndPosed() {
        val l = AvatarGeometry.layout(defaults)
        for (n in listOf("shoulder", "elbow", "wrist", "hip", "knee", "ankle")) {
            val a = l.worldOf("${n}_L"); val b = l.worldOf("${n}_R")
            assertEquals(a.x, -b.x, 1e-5f); assertEquals(a.y, b.y, 1e-5f); assertEquals(a.z, b.z, 1e-5f)
            val pa = l.posedWorld("${n}_L"); val pb = l.posedWorld("${n}_R")
            assertEquals(pa.x, -pb.x, 1e-4f); assertEquals(pa.y, pb.y, 1e-4f); assertEquals(pa.z, pb.z, 1e-4f)
        }
    }

    @Test fun aPoseMovesWristsOutwardAndDown() {
        val l = AvatarGeometry.layout(defaults)
        val rest = l.worldOf("wrist_L")
        val posed = l.posedWorld("wrist_L")
        assertTrue(posed.x > rest.x + 0.08f)
        assertTrue(posed.y > rest.y)             // swinging out lifts the hand slightly
        assertTrue(posed.y < l.worldOf("shoulder_L").y - 0.4f)
    }

    @Test fun parts_haveFiniteUnitNormalsAndValidIndices() {
        val l = AvatarGeometry.layout(defaults)
        val parts = AvatarGeometry.parts(l)
        assertTrue(parts.size >= 20)
        for (p in parts) {
            MeshAsserts.assertFinite(p.mesh)
            MeshAsserts.assertUnitNormals(p.mesh)
            MeshAsserts.assertIndicesInRange(p.mesh)
            assertTrue("${p.id} empty", p.mesh.triangleCount > 0)
            assertNotNull(l.joint(p.joint))
        }
        assertEquals(parts.map { it.id }.toSet().size, parts.size)
    }

    @Test fun parts_triangleWindingFacesOutwardFromAxis() {
        val l = AvatarGeometry.layout(defaults)
        val parts = AvatarGeometry.parts(l)
        val radial = listOf("torso", "pelvis", "neck", "upperArm_L", "upperArm_R", "foreArm_L", "foreArm_R",
            "thigh_L", "thigh_R", "shin_L", "shin_R")
        for (id in radial) {
            val p = parts.first { it.id == id }
            val m = p.mesh
            var checked = 0
            for (t in 0 until m.triangleCount) {
                val n = MeshAsserts.faceNormal(m, t)
                val area2 = n[0] * n[0] + n[1] * n[1] + n[2] * n[2]
                if (area2 < 1e-14f) continue
                val c = MeshAsserts.centroid(m, t)
                val len = Math.sqrt(area2.toDouble()).toFloat()
                if (abs(n[1]) / len > 0.85f) continue           // caps / poles
                // axis of limbs sits at the joint x/z offset; for torso parts the axis is x = z = 0 in joint space
                val d = n[0] * c[0] + n[2] * c[2]
                assertTrue("$id triangle $t faces inward", d > 0f)
                checked++
            }
            assertTrue("$id: nothing checked", checked > 0)
        }
    }

    @Test fun parts_skullAndHairFaceOutwardFromHeadCentre() {
        val l = AvatarGeometry.layout(defaults)
        val parts = AvatarGeometry.parts(l)
        val hw = l.worldOf("head")
        val centre = floatArrayOf(l.headCenter.x - hw.x, l.headCenter.y - hw.y, l.headCenter.z - hw.z)
        for (id in listOf("skull", "hair")) {
            MeshAsserts.assertOutward(parts.first { it.id == id }.mesh, { c ->
                floatArrayOf(c[0] - centre[0], c[1] - centre[1], c[2] - centre[2])
            })
        }
    }

    @Test fun posedBounds_standOnFloorAndMatchHeight() {
        val l = AvatarGeometry.layout(defaults)
        val parts = AvatarGeometry.parts(l)
        val b = posedBounds(l, parts)
        assertTrue("feet should be at y~0, was ${b[1]}", abs(b[1]) < 0.012f)
        assertEquals(l.heightM, b[4], 0.015f)
        // width: arms in a slight A-pose stay within about 0.45 of height each side
        assertTrue(b[3] < 0.45f * l.heightM && b[0] > -0.45f * l.heightM)
        // body sits in front of nothing weird: depth under 0.25 H
        assertTrue(b[5] - b[2] < 0.30f * l.heightM)
    }

    @Test fun posedBounds_symmetricLeftRight() {
        val l = AvatarGeometry.layout(defaults)
        val parts = AvatarGeometry.parts(l)
        val b = posedBounds(l, parts)
        assertEquals(-b[0], b[3], 0.004f)
    }

    @Test fun posedBounds_scaleWithHeightAcrossSamplePeople() {
        for (s in SamplePeople.all) {
            val l = AvatarGeometry.layout(s.params)
            val parts = AvatarGeometry.parts(l)
            val b = posedBounds(l, parts)
            assertEquals("feet ${s.params.heightCm}", 0f, b[1], 0.015f)
            assertEquals("height ${s.params.heightCm}", s.params.heightCm / 100f, b[4], 0.02f)
            parts.forEach { MeshAsserts.assertUnitNormals(it.mesh) }
        }
    }

    @Test fun sampleParamsAreDiverse() {
        val heights = SamplePeople.all.map { it.params.heightCm }.toSet()
        val skins = SamplePeople.all.map { it.params.colors.skin }.toSet()
        assertTrue(SamplePeople.all.size >= 5)
        assertEquals(SamplePeople.all.size, heights.size)
        assertEquals(SamplePeople.all.size, skins.size)
    }

    @Test fun extremeInputsAreClampedAndStayFinite() {
        val l = AvatarGeometry.layout(
            AvatarParams(heightCm = 1000f, shoulderWidthCm = 0f, chestCm = 1f, waistCm = 9999f, hipCm = -5f, thighCm = 0f,
                armLengthCm = 0f, legLengthCm = 0f, torsoLengthCm = 0f, massFactor = 9f),
        )
        for (p in AvatarGeometry.parts(l)) MeshAsserts.assertFinite(p.mesh)
    }

    @Test fun shoeSolesLieOnTheFloor() {
        val l = AvatarGeometry.layout(defaults)
        val shoe = AvatarGeometry.shoe(l)
        assertEquals(-l.ankleY, shoe.bounds()[1], 1e-5f)
        // toe is in front of the ankle, heel behind
        val b = shoe.bounds()
        assertTrue(b[5] > 0.08f && b[2] < 0f)
    }

    @Test fun genericFaceHasEyesBrowsNoseMouthInFrontOfSkull() {
        val l = AvatarGeometry.layout(defaults)
        val hw = l.worldOf("head")
        val c = V3(l.headCenter.x - hw.x, l.headCenter.y - hw.y, l.headCenter.z - hw.z)
        val parts = GenericFace.parts(l.head, c)
        assertEquals(8, parts.size)
        for (p in parts) {
            MeshAsserts.assertFinite(p.mesh)
            assertTrue("${p.id} behind head centre", p.mesh.bounds()[5] > c.z + l.head.rz * 0.5f)
        }
        // eyes symmetric
        val eyeL = parts.first { it.id == "eye_L" }.mesh.bounds()
        val eyeR = parts.first { it.id == "eye_R" }.mesh.bounds()
        assertEquals(eyeL[0], -eyeR[3], 1e-4f)
    }

    @Test fun faceFit_hugsTheSkullAndPointsForward() {
        val l = AvatarGeometry.layout(defaults)
        val sample = SampleFaceAsset.generate(64)
        val fit = FaceFit.fit(sample.meshVertices, sample.meshUvs, sample.meshIndices, l.head, centerY = -0.04f * l.head.ry * 2f)
        assertNotNull(fit)
        fit!!
        val vc = fit.positions.size / 3
        assertEquals(vc, fit.uvs.size / 2)
        var sumNz = 0f
        for (i in 0 until vc) {
            val x = fit.positions[i * 3]; val y = fit.positions[i * 3 + 1]; val z = fit.positions[i * 3 + 2]
            assertTrue(x.isFinite() && y.isFinite() && z.isFinite())
            assertTrue("vertex $i is buried (z=$z < surface=${l.head.surfaceZ(x, y)})", z >= l.head.surfaceZ(x, y) - 0.006f)
            assertTrue("vertex $i floats far from the skull", z <= l.head.surfaceZ(x, y) + 0.05f)
            assertTrue(abs(x) <= l.head.rx)
            sumNz += fit.normals[i * 3 + 2]
        }
        assertTrue("normals should face the viewer", sumNz > 0f)
        // the centre of the face (nose area) is the most forward point of the mesh
        val maxZ = (0 until vc).maxOf { fit.positions[it * 3 + 2] }
        assertTrue(maxZ > l.head.rz * 0.9f)
    }

    @Test fun faceFit_fixesFlippedWindingAndRejectsBadAssets() {
        val l = AvatarGeometry.layout(defaults)
        val s = SampleFaceAsset.generate(64)
        val flipped = MeshData.flippedWinding(s.meshIndices)
        val fit = FaceFit.fit(s.meshVertices, s.meshUvs, flipped, l.head, 0f)!!
        var sumNz = 0f
        for (i in 0 until fit.positions.size / 3) sumNz += fit.normals[i * 3 + 2]
        assertTrue(sumNz > 0f)
        assertNull(FaceFit.fit(s.meshVertices, FloatArray(4), s.meshIndices, l.head, 0f))
        assertNull(FaceFit.fit(s.meshVertices, s.meshUvs, intArrayOf(0, 1, 99999), l.head, 0f))
        assertNull(FaceFit.fit(FloatArray(0), FloatArray(0), IntArray(0), l.head, 0f))
    }

    @Test fun sampleFaceAssetIsConsistent() {
        val f = SampleFaceAsset.generate(128)
        assertEquals(128, f.textureSize)
        assertEquals(128 * 128, f.textureArgb.size)
        assertEquals(f.meshVertices.size / 3 * 2, f.meshUvs.size)
        assertTrue(f.meshIndices.all { it in 0 until f.meshVertices.size / 3 })
        assertTrue(f.meshUvs.all { it in 0f..1f })
        // centre pixel opaque, corner pixel transparent (feathered disc)
        assertEquals(255, f.textureArgb[64 * 128 + 64] ushr 24)
        assertEquals(0, f.textureArgb[0] ushr 24)
        assertFalse(f.textureArgb.all { it == f.textureArgb[64 * 128 + 64] })
        f.clear()
        assertTrue(f.textureArgb.all { it == 0 })
    }
}
