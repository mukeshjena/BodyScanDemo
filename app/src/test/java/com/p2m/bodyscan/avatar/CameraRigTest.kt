package com.p2m.bodyscan.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraRigTest {
    @Test fun zoomAndPitchAreClamped() {
        assertEquals(CameraRig.MIN_ZOOM, CameraRig.clampZoom(0.01f), 0f)
        assertEquals(CameraRig.MAX_ZOOM, CameraRig.clampZoom(9f), 0f)
        assertEquals(1f, CameraRig.clampZoom(1f), 0f)
        assertEquals(CameraRig.MIN_PITCH, CameraRig.clampPitch(-90f), 0f)
        assertEquals(CameraRig.MAX_PITCH, CameraRig.clampPitch(90f), 0f)
    }

    @Test fun wrapDegreesStaysInHalfTurn() {
        assertEquals(-170f, CameraRig.wrapDegrees(190f), 1e-3f)
        assertEquals(170f, CameraRig.wrapDegrees(-190f), 1e-3f)
        assertEquals(10f, CameraRig.wrapDegrees(370f), 1e-3f)
    }

    @Test fun narrowerViewNeedsMoreDistance() {
        // portrait: vertical scale 2.33, horizontal scale 1.1 -> vertical limited; landscape: width is generous
        val portrait = CameraRig.fittedDistance(1.7f, 2.33f, 1.1f)
                val tall = CameraRig.fittedDistance(1.95f, 2.33f, 1.1f)
        assertTrue(portrait > 2f)
        assertTrue(tall > portrait)
        // a very wide-angle horizontal scale (narrow screen) becomes width-limited
        assertTrue(CameraRig.fittedDistance(1.7f, 2.33f, 1.1f) < CameraRig.fittedDistance(1.7f, 2.33f, 4.5f))
    }

    @Test fun eyeOrbitsTargetAtDistance() {
        val t = CameraRig.target(1.7f)
        val e = CameraRig.eye(t, 3f, 20f)
        val dy = e.y - t.y; val dz = e.z - t.z
        assertEquals(3f, Math.sqrt((dy * dy + dz * dz).toDouble()).toFloat(), 1e-4f)
        assertTrue(e.y > t.y && e.z > t.z)
        assertEquals(0f, e.x, 0f)
    }

    @Test fun autoRotateWaitsForIdle() {
        assertFalse(CameraRig.spinActive(1f))
        assertTrue(CameraRig.spinActive(3f))
        assertEquals(0f, CameraRig.spinFactor(1f), 0f)
        assertEquals(1f, CameraRig.spinFactor(10f), 0f)
    }
}
