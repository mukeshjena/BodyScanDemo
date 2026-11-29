package com.p2m.bodyscan.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseSmootherTest {
    @Test fun firstFrameUnchangedAndVisibilityPreserved() {
        val s = PoseSmoother()
        val f = TestPoses.standing(t = 0)
        val out = s.smooth(f)
        assertEquals(f.image[Lm.NOSE].x, out.image[Lm.NOSE].x, 0f)
        assertEquals(f.image[Lm.NOSE].visibility, out.image[Lm.NOSE].visibility, 0f)
        assertEquals(Lm.COUNT, out.world.size)
    }

    @Test fun jitterIsReduced() {
        val s = PoseSmoother()
        var last = s.smooth(TestPoses.standing(cx = 0.5f, t = 0))
        var maxDev = 0f
        for (i in 1..60) {
            val jitter = if (i % 2 == 0) 0.01f else -0.01f
            last = s.smooth(TestPoses.standing(cx = 0.5f + jitter, t = i * 33L))
            if (i > 10) maxDev = maxOf(maxDev, kotlin.math.abs(last.image[Lm.NOSE].x - 0.5f))
        }
        assertTrue("dev=$maxDev", maxDev < 0.008f)
    }

    @Test fun emptyFramePassesThroughAndResetsAfterMisses() {
        val s = PoseSmoother(resetAfterMissing = 2)
        s.smooth(TestPoses.standing(cx = 0.2f, t = 0))
        val empty = PoseFrame(10, emptyList(), emptyList(), 1, 1)
        assertEquals(false, s.smooth(empty).hasPerson)
        s.smooth(empty)
        val out = s.smooth(TestPoses.standing(cx = 0.8f, t = 20))
        assertEquals(0.8f, out.image[Lm.NOSE].x, 1e-5f) // filter was reset: no lag from 0.2
    }
}
