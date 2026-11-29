package com.p2m.bodyscan.vision

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OneEuroFilterTest {
    @Test fun firstSampleIsPassedThrough() {
        assertEquals(3f, OneEuroFilter().filter(3f, 0.0), 0f)
    }

    @Test fun constantSignalStaysConstant() {
        val f = OneEuroFilter()
        var y = 0f
        for (i in 0 until 50) y = f.filter(2f, i / 30.0)
        assertEquals(2f, y, 1e-4f)
    }

    @Test fun reducesJitter() {
        val rnd = Random(1)
        val f = OneEuroFilter(minCutoff = 1f, beta = 0f)
        var rawErr = 0.0
        var filtErr = 0.0
        for (i in 0 until 300) {
            val x = 0.5f + (rnd.nextFloat() - 0.5f) * 0.02f
            val y = f.filter(x, i / 30.0)
            if (i > 30) { rawErr += abs(x - 0.5f); filtErr += abs(y - 0.5f) }
        }
        assertTrue("filtered=$filtErr raw=$rawErr", filtErr < rawErr * 0.6)
    }

    @Test fun followsFastMotionWithBeta() {
        val slow = OneEuroFilter(minCutoff = 0.5f, beta = 0f)
        val fast = OneEuroFilter(minCutoff = 0.5f, beta = 5f)
        var ys = 0f
        var yf = 0f
        for (i in 0 until 30) {
            val x = if (i < 10) 0f else 1f
            ys = slow.filter(x, i / 30.0)
            yf = fast.filter(x, i / 30.0)
        }
        assertTrue(yf > ys)
    }

    @Test fun duplicateTimestampReturnsPrevious() {
        val f = OneEuroFilter()
        f.filter(1f, 0.0)
        assertEquals(1f, f.filter(5f, 0.0), 0f)
    }

    @Test fun resetRestartsFilter() {
        val f = OneEuroFilter()
        f.filter(1f, 0.0); f.filter(1f, 0.1)
        f.reset()
        assertEquals(9f, f.filter(9f, 0.2), 0f)
    }
}
