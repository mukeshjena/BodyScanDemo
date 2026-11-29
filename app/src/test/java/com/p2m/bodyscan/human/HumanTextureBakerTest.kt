package com.p2m.bodyscan.human

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanTextureBakerTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun sharpenKeepsFlatImagesAndBoostsEdges() {
        val w = 20; val h = 20
        val flat = IntArray(w * h) { rgb(100, 100, 100) }
        val f = HumanTextureBaker.sharpen(flat, w, h)
        assertTrue(f.all { (it and 0xFF) in 99..101 })
        // vertical edge: dark | light. Sharpening must overshoot slightly on both sides of the edge.
        val edge = IntArray(w * h) { if (it % w < w / 2) rgb(80, 80, 80) else rgb(160, 160, 160) }
        val e = HumanTextureBaker.sharpen(edge, w, h)
        val row = 10 * w
        assertTrue("dark side below original", (e[row + w / 2 - 1] and 0xFF) < 80)
        assertTrue("light side above original", (e[row + w / 2] and 0xFF) > 160)
        assertEquals("far from the edge nothing changes", 80, e[row + 2] and 0xFF)
    }

    @Test fun mixAndMeanColour() {
        assertEquals(rgb(50, 100, 128), HumanTextureBaker.mixArgb(rgb(0, 0, 0), rgb(100, 200, 255), 0.5f))
        val n = 1000
        val col = IntArray(n) { rgb(10, 20, 30) }
        val have = BooleanArray(n) { true }
        val y = ShortArray(n) { 500 }
        assertEquals(rgb(10, 20, 30), HumanTextureBaker.meanColor(col, have, y, 0.4f, 0.6f))
        assertEquals("nothing in range -> 0", 0, HumanTextureBaker.meanColor(col, have, y, 0.8f, 0.9f))
    }

    @Test fun insideDistanceIsZeroOutsideAndGrowsInside() {
        val w = 30; val h = 30
        val mask = ByteArray(w * h) { if (it % w in 5..24 && it / w in 5..24) 1 else 0 }
        val d = HumanTextureBaker.insideDistance(mask, w, h)
        assertEquals(0, d[0])
        assertTrue(d[15 * w + 15] > d[5 * w + 15])
        assertTrue(d[5 * w + 15] >= 1)
    }

    /** A front-facing quad textured from a solid front photo: every covered texel takes the photo colour. */
    @Test fun frontPhotoPaintsFrontFacingSurface() {
        val w = 100; val h = 200
        val px = IntArray(w * h) { rgb(200, 30, 30) }
        val mask = ByteArray(w * h) { 1 }
        val lx = FloatArray(33) { 50f }; val ly = FloatArray(33) { 100f }
        // landmark rows spread over the figure so the vertical mapping is well-defined
        ly[27] = 180f; ly[28] = 180f; ly[25] = 140f; ly[26] = 140f; ly[23] = 110f; ly[24] = 110f; ly[11] = 60f; ly[12] = 60f
        ly[7] = 20f; ly[8] = 20f; ly[2] = 22f; ly[5] = 22f; ly[9] = 28f; ly[10] = 28f
        val view = PhotoView(ViewKind.FRONT, w, h, px, mask, lx, ly, 5, 195)
        val lm = AvatarLandmarks(0f, 0.08f, 0.45f, 0.9f, 1.4f, 1.7f, eyeY = 1.6f, mouthY = 1.52f)
        // quad facing +z spanning x in [-0.2, 0.2], y in [0.3, 1.5]
        val pos = floatArrayOf(-0.2f, 0.3f, 0f, 0.2f, 0.3f, 0f, 0.2f, 1.5f, 0f, -0.2f, 1.5f, 0f)
        val nrm = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 0f, 1f)
        val uv = floatArrayOf(0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f)
        val tex = HumanTextureBaker.bake(pos, nrm, uv, intArrayOf(0, 1, 2, 0, 2, 3), lm, PhotoViews(view, null, null), rgb(0, 0, 255), size = 64)
        val c = tex[32 * 64 + 32]
        assertTrue("red", ((c shr 16) and 0xFF) > 150 && (c and 0xFF) < 80)
    }

    /** The side photo must also paint the far side (normal pointing to -x) through the mirrored projector. */
    @Test fun sidePhotoPaintsBothSides() {
        val w = 100; val h = 200
        val px = IntArray(w * h) { rgb(30, 200, 30) }
        val mask = ByteArray(w * h) { 1 }
        val lx = FloatArray(33) { 50f }; val ly = FloatArray(33) { 100f }
        ly[27] = 180f; ly[28] = 180f; ly[25] = 140f; ly[26] = 140f; ly[23] = 110f; ly[24] = 110f; ly[11] = 60f; ly[12] = 60f
        ly[7] = 20f; ly[8] = 20f; ly[2] = 22f; ly[5] = 22f; ly[9] = 28f; ly[10] = 28f
        val front = PhotoView(ViewKind.FRONT, w, h, IntArray(w * h) { rgb(0, 0, 0) }, ByteArray(w * h), lx, ly, 5, 195)
        val side = PhotoView(ViewKind.SIDE, w, h, px, mask, lx, ly, 5, 195, zSign = 1f, nearLeft = true)
        val lm = AvatarLandmarks(0f, 0.08f, 0.45f, 0.9f, 1.4f, 1.7f)
        for (sign in listOf(1f, -1f)) {   // normal +x (near side) and -x (far side)
            val pos = floatArrayOf(0f, 0.3f, -0.1f, 0f, 0.3f, 0.1f, 0f, 1.5f, 0.1f, 0f, 1.5f, -0.1f)
            val nrm = floatArrayOf(sign, 0f, 0f, sign, 0f, 0f, sign, 0f, 0f, sign, 0f, 0f)
            val uv = floatArrayOf(0.1f, 0.1f, 0.9f, 0.1f, 0.9f, 0.9f, 0.1f, 0.9f)
            val tex = HumanTextureBaker.bake(pos, nrm, uv, intArrayOf(0, 1, 2, 0, 2, 3), lm, PhotoViews(front, null, side), rgb(0, 0, 255), size = 64)
            val c = tex[32 * 64 + 32]
            assertTrue("green for normal x=$sign", ((c shr 8) and 0xFF) > 150 && (c and 0xFF) < 80)
        }
    }
}
