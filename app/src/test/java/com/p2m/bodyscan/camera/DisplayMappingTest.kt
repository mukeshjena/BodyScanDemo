package com.p2m.bodyscan.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class DisplayMappingTest {
    @Test fun fitLetterboxesWideView() {
        // 480x640 portrait frame in a 1000x1000 view: scale 1000/640, centred horizontally
        val m = DisplayMapping(480, 640, 1000f, 1000f, fill = false)
        assertEquals(1000f / 640f, m.scale, 1e-4f)
        assertEquals(0f, m.y(0f), 1e-3f)
        assertEquals(1000f, m.y(1f), 1e-3f)
        assertEquals(125f, m.x(0f), 1e-2f)
        assertEquals(875f, m.x(1f), 1e-2f)
    }

    @Test fun fillCropsAndCentres() {
        val m = DisplayMapping(480, 640, 1000f, 1000f, fill = true)
        assertEquals(1000f / 480f, m.scale, 1e-4f)
        assertEquals(0f, m.x(0f), 1e-3f)
        assertEquals(1000f, m.x(1f), 1e-3f)
        assertEquals(500f, m.y(0.5f), 1e-2f)
    }

    @Test fun inverseRoundTrips() {
        val m = DisplayMapping(640, 480, 800f, 1200f, fill = false)
        assertEquals(0.3f, m.nx(m.x(0.3f)), 1e-5f)
        assertEquals(0.8f, m.ny(m.y(0.8f)), 1e-5f)
    }

    @Test fun zeroFrameDoesNotCrash() {
        val m = DisplayMapping(0, 0, 100f, 100f)
        assertEquals(1f, m.scale, 0f)
    }
}
