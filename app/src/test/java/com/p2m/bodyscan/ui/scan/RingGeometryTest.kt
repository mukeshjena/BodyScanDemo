package com.p2m.bodyscan.ui.scan

import com.p2m.bodyscan.vision.PersonMask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RingGeometryTest {
    private val extent = BodyExtent(0.1f, 0.9f, 0.5f, FloatArray(BodyExtent.SAMPLES) { 0.2f })

    @Test fun sweepIsFeetHeadFeetWithEasing() {
        assertEquals(0f, RingGeometry.sweepFraction(0, 2500), 1e-4f)
        assertEquals(1f, RingGeometry.sweepFraction(1250, 2500), 1e-4f)
        assertEquals(0f, RingGeometry.sweepFraction(2500, 2500), 1e-4f)
        assertTrue(RingGeometry.sweepFraction(250, 2500) < 0.2f) // ease-in is slower than linear
        assertEquals(
            RingGeometry.sweepFraction(500, 2500), RingGeometry.sweepFraction(2000, 2500), 1e-4f,
        )
    }

    @Test fun ringWrapsBodyWidthTimes125() {
        val r = RingGeometry.compute(extent, 0.75f, 1250, 2500, ghosts = 0).single()
        assertEquals(0.1f, r.cy, 1e-3f)
        assertEquals((0.2f * 1.25f + RingGeometry.MARGIN) / 2f, r.rx, 1e-4f)
        assertEquals(0.5f, r.cx, 1e-6f)
    }

    @Test fun ghostsFadeAndLagBehind() {
        val rings = RingGeometry.compute(extent, 0.75f, 600, 2500, ghosts = 3)
        assertEquals(4, rings.size)
        assertEquals(1f, rings[0].alpha, 1e-6f)
        assertTrue(rings[1].alpha < 1f && rings[1].alpha > rings[3].alpha)
        assertTrue(rings[1].cy > rings[0].cy) // rising: ghosts are lower on screen
    }

    @Test fun ellipseSquishUsesAspect() {
        val r = RingGeometry.compute(extent, 0.5f, 0, 2500, ghosts = 0).single()
        assertEquals(r.rx * RingGeometry.SQUISH * 0.5f, r.ry, 1e-6f)
    }

    @Test fun minWidthFloor() {
        val thin = BodyExtent(0f, 1f, 0.5f, FloatArray(BodyExtent.SAMPLES) { 0f })
        assertEquals(RingGeometry.MIN_WIDTH / 2f, RingGeometry.compute(thin, 1f, 0, 2500, 0).single().rx, 1e-6f)
    }

    @Test fun extentFromMask() {
        val w = 20
        val h = 40
        val data = ByteArray(w * h)
        for (y in 5..34) for (x in 6..13) data[y * w + x] = 1
        val e = BodyExtent.fromMask(PersonMask(w, h, data))
        assertNotNull(e)
        assertEquals(5f / h, e!!.topY, 1e-4f)
        assertEquals(35f / h, e.bottomY, 1e-4f)
        assertEquals(0.5f, e.centerX, 1e-4f)
        assertEquals(8f / w, e.widthAt(0.5f), 1e-3f)
    }

    @Test fun emptyMaskIsNull() {
        assertNull(BodyExtent.fromMask(PersonMask(10, 10, ByteArray(100))))
    }
}
