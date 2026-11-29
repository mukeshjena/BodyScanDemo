package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.Landmark
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PoseFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCaptureStoreTest {
    private fun frame(vis: Float, category: CategoryFrame? = null) = VisionFrame(
        PoseFrame(0, List(Lm.COUNT) { Landmark(0.5f, 0.5f, 0f, vis) }, emptyList(), 640, 480), null, category,
    )

    private fun checker(w: Int, h: Int) =
        IntArray(w * h) { if ((it % w + it / w) % 2 == 0) -1 else 0xFF000000.toInt() }

    @Test fun keepsBestN() {
        val store = FrameCaptureStore(3)
        listOf(0.5f, 0.9f, 0.7f, 0.6f, 0.95f, 0.3f).forEach { store.offer(ScanStepType.FRONT, frame(it), it) }
        assertEquals(listOf(0.95f, 0.9f, 0.7f), store.snapshot()[ScanStepType.FRONT]!!.map { it.quality })
    }

    @Test fun rejectsWorseWhenFull() {
        val store = FrameCaptureStore(1)
        assertTrue(store.offer(ScanStepType.SIDE, frame(0.8f), 0.8f))
        assertFalse(store.offer(ScanStepType.SIDE, frame(0.5f), 0.5f))
    }

    @Test fun clearStepAndAll() {
        val store = FrameCaptureStore(2)
        store.offer(ScanStepType.FRONT, frame(0.8f), 0.8f)
        store.offer(ScanStepType.SIDE, frame(0.8f), 0.8f)
        store.clearStep(ScanStepType.FRONT)
        assertEquals(setOf(ScanStepType.SIDE), store.snapshot().keys)
        store.clear()
        assertTrue(store.snapshot().isEmpty())
    }

    @Test fun laplacianFlatIsZeroAndEdgesAreSharper() {
        val w = 16
        val h = 16
        val flat = IntArray(w * h) { 0xFF808080.toInt() }
        val blurry = IntArray(w * h) { val v = 100 + (it % w) * 4; (0xFF shl 24) or (v shl 16) or (v shl 8) or v }
        assertEquals(0.0, FrameQuality.laplacianVariance(flat, w, h), 1e-9)
        assertTrue(FrameQuality.laplacianVariance(checker(w, h), w, h) > FrameQuality.laplacianVariance(blurry, w, h))
    }

    @Test fun scorePrefersVisibleAndSharp() {
        val w = 16
        val h = 16
        val sharp = CategoryFrame(w, h, ByteArray(w * h), checker(w, h))
        val soft = CategoryFrame(w, h, ByteArray(w * h), IntArray(w * h) { 0xFF808080.toInt() })
        assertTrue(FrameQuality.score(frame(0.9f, sharp)) > FrameQuality.score(frame(0.9f, soft)))
        assertTrue(FrameQuality.score(frame(0.9f, sharp)) > FrameQuality.score(frame(0.5f, sharp)))
    }
}
