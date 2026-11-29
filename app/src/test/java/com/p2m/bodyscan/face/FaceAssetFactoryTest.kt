package com.p2m.bodyscan.face

import com.p2m.bodyscan.avatar.FaceAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class FaceAssetFactoryTest {
    private val canonical = FaceTestFixtures.canonical
    private val n = 468

    @Test fun canonicalDataIsSane() {
        assertEquals(468, canonical.vertexCount)
        assertEquals(898 * 3, canonical.triangles.size)
        assertTrue(canonical.triangles.all { it in 0 until n })
        assertTrue(canonical.uv.all { it in 0f..1f })
    }

    /** Landmarks are an exact affine image of the canonical UV layout, so the warp must invert that affine map. */
    private fun affineLandmarks(): FaceLandmarks {
        val xyz = FloatArray(n * 3)
        for (i in 0 until n) {
            val u = canonical.uv[2 * i]; val v = canonical.uv[2 * i + 1]
            xyz[3 * i] = 0.1f + 0.8f * u
            xyz[3 * i + 1] = 0.1f + 0.8f * (1f - v)
        }
        return FaceLandmarks(xyz)
    }

    @Test fun checkerboardUnwrapsThroughKnownAffineMap() {
        val sw = 512; val sh = 512
        val src = IntArray(sw * sh) { i ->
            val x = i % sw; val y = i / sw
            val r = x * 255 / sw; val g = y * 255 / sh
            (0xFF shl 24) or (r shl 16) or (g shl 8) or (if (((x / 32) + (y / 32)) % 2 == 0) 40 else 220)
        }
        val size = 512
        val asset = FaceAssetFactory.fromPixels(src, sw, sh, affineLandmarks(), canonical, size)
        var covered = 0; var checked = 0; var maxErr = 0
        for (y in 0 until size) for (x in 0 until size) {
            val p = asset.textureArgb[y * size + x]
            if ((p ushr 24) == 0) continue
            covered++
            if ((p ushr 24) != 255) continue
            val sx = (0.1f + 0.8f * (x + 0.5f) / size) * sw - 0.5f
            val sy = (0.1f + 0.8f * (y + 0.5f) / size) * sh - 0.5f
            val er = ((sx * 255 / sw) - ((p shr 16) and 0xFF)).toInt()
            val eg = ((sy * 255 / sh) - ((p shr 8) and 0xFF)).toInt()
            maxErr = maxOf(maxErr, abs(er), abs(eg)); checked++
        }
        assertTrue("coverage ${covered.toFloat() / (size * size)}", covered > size * size * 0.3f)
        assertTrue(checked > 1000)
        assertTrue("max channel error $maxErr", maxErr <= 2)
        // transparent corners, and a soft (partially transparent) rim
        assertEquals(0, asset.textureArgb[0] ushr 24)
        assertTrue(asset.textureArgb.any { val a = it ushr 24; a in 1..254 })
    }

    @Test fun checkerPatternSurvivesTheWarp() {
        val sw = 512; val sh = 512
        val src = IntArray(sw * sh) { i -> if ((((i % sw) / 16) + ((i / sw) / 16)) % 2 == 0) 0xFFFFFFFF.toInt() else 0xFF000000.toInt() }
        val size = 256
        val asset = FaceAssetFactory.fromPixels(src, sw, sh, affineLandmarks(), canonical, size)
        var dark = 0; var light = 0
        for (p in asset.textureArgb) if ((p ushr 24) == 255) { if ((p and 0xFF) < 64) dark++ else if ((p and 0xFF) > 192) light++ }
        assertTrue(dark > 1000 && light > 1000)
        assertTrue(abs(dark - light) < (dark + light) / 4)
    }

    @Test fun meshGeometryIsInCanonicalHeadFrame() {
        val w = 1000; val h = 1000
        val lm = FaceTestFixtures.landmarks(w, h, 0.4f)
        val src = IntArray(w * h) { 0xFF808080.toInt() }
        val asset = FaceAssetFactory.fromPixels(src, w, h, lm, canonical, 128)
        val v = asset.meshVertices
        assertEquals(n * 3, v.size)
        assertEquals(n * 2, asset.meshUvs.size)
        assertEquals(898 * 3, asset.meshIndices.size)
        val width = hypot(v[3 * 454] - v[3 * 234], v[3 * 454 + 1] - v[3 * 234 + 1])
        assertEquals(1f, width, 0.02f)
        assertTrue(v[3 * 454] > v[3 * 234])             // person's left (+x) on the right
        assertTrue(v[3 * 10 + 1] > v[3 * 152 + 1])      // forehead above chin (+y up)
        assertTrue(v[3 * 1 + 2] > v[3 * 234 + 2] + 0.3f) // nose toward the viewer (+z)
        val xs = (0 until n).map { v[3 * it] }
        assertEquals(0f, (xs.max() + xs.min()) / 2, 1e-3f)
        // UVs: v measured from the top, so the forehead (top) has a smaller v than the chin
        assertTrue(asset.meshUvs[2 * 10 + 1] < asset.meshUvs[2 * 152 + 1])
    }

    @Test fun yawedPhotoIsDerotatedToFrontal() {
        val w = 1000; val h = 1000
        val src = IntArray(w * h) { 0xFF808080.toInt() }
        val a = FaceAssetFactory.canonicalHeadFrame(FaceTestFixtures.landmarks(w, h, 0.4f), w, h)
        val b = FaceAssetFactory.canonicalHeadFrame(FaceTestFixtures.landmarks(w, h, 0.4f, yawDeg = 12f, pitchDeg = 6f), w, h)
        var maxD = 0f
        for (i in a.indices) maxD = maxOf(maxD, abs(a[i] - b[i]))
        assertTrue("max vertex diff $maxD", maxD < 0.05f)
        assertEquals(src.size, w * h)
    }

    @Test fun matchToSkinMovesTextureTowardTarget() {
        val w = 600; val h = 600
        val src = IntArray(w * h) { 0xFFE6B8A0.toInt() } // light skin
        val lm = FaceTestFixtures.landmarks(w, h, 0.6f)
        val asset = FaceAssetFactory.fromPixels(src, w, h, lm, canonical, 256)
        val target = 0xFF8D5A3C.toInt() // darker skin
        fun meanAt(asset: FaceAsset): IntArray {
            val i = FaceIdx.CHEEK_SAMPLES[0]
            val px = (asset.meshUvs[2 * i] * asset.textureSize).toInt()
            val py = (asset.meshUvs[2 * i + 1] * asset.textureSize).toInt()
            val p = asset.textureArgb[py * asset.textureSize + px]
            return intArrayOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)
        }
        val before = meanAt(asset)
        matchToSkin(asset, target, strength = 1f)
        val after = meanAt(asset)
        val tgt = intArrayOf(0x8D, 0x5A, 0x3C)
        fun dist(a: IntArray) = (0..2).sumOf { abs(a[it] - tgt[it]) }
        assertTrue("before ${before.toList()} after ${after.toList()}", dist(after) < dist(before) / 2)
        assertEquals(0, asset.textureArgb[0] ushr 24) // transparent stays transparent
    }

    @Test fun labRoundTrip() {
        val lab = FloatArray(3)
        for (c in intArrayOf(0xFF102030.toInt(), 0xFFE6B8A0.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt())) {
            ColorLab.toLab(c, lab)
            val back = ColorLab.toArgb(lab[0], lab[1], lab[2], 255)
            for (s in intArrayOf(16, 8, 0)) assertTrue(abs(((c shr s) and 0xFF) - ((back shr s) and 0xFF)) <= 1)
        }
    }
}
