package com.p2m.bodyscan.vision

import org.junit.Assert.assertEquals
import org.junit.Test

class CategoryBuilderTest {
    private val w = 100
    private val h = 200

    private fun pose(): PoseFrame {
        var p = TestPoses.standing(cx = 0.5f, top = 0.1f, bottom = 0.9f)
        p = TestPoses.withLandmark(p, Lm.NOSE, 0.5f, 0.12f)
        p = TestPoses.withLandmark(p, Lm.L_EYE, 0.48f, 0.10f)
        p = TestPoses.withLandmark(p, Lm.R_EYE, 0.52f, 0.10f)
        p = TestPoses.withLandmark(p, Lm.L_EAR, 0.45f, 0.11f)
        p = TestPoses.withLandmark(p, Lm.R_EAR, 0.55f, 0.11f)
        p = TestPoses.withLandmark(p, Lm.L_WRIST, 0.30f, 0.5f)
        p = TestPoses.withLandmark(p, Lm.R_WRIST, 0.70f, 0.5f)
        p = TestPoses.withLandmark(p, Lm.L_ELBOW, 0.33f, 0.4f)
        p = TestPoses.withLandmark(p, Lm.R_ELBOW, 0.67f, 0.4f)
        return p
    }

    private fun mask(): ByteArray {
        val m = ByteArray(w * h)
        for (y in 2 until 190) for (x in 30 until 70) m[y * w + x] = 1
        return m
    }

    private fun at(c: ByteArray, x: Int, y: Int) = c[y * w + x]

    @Test fun backgroundStaysBackground() {
        val c = CategoryBuilder.build(mask(), w, h, pose())
        assertEquals(CategoryBuilder.BG, at(c, 10, 100))
    }

    @Test fun faceHairClothes() {
        val c = CategoryBuilder.build(mask(), w, h, pose())
        assertEquals(CategoryBuilder.FACE, at(c, 50, 25))
        assertEquals(CategoryBuilder.HAIR, at(c, 50, 5))
        assertEquals(CategoryBuilder.CLOTHES, at(c, 50, 75))
        assertEquals(CategoryBuilder.CLOTHES, at(c, 50, 140))
        assertEquals(CategoryBuilder.OTHER, at(c, 50, 185))
    }

    @Test fun handsAreSkin() {
        val c = CategoryBuilder.build(mask(), w, h, pose())
        assertEquals(CategoryBuilder.SKIN, at(c, 31, 100))
    }

    @Test fun noPersonPoseMarksMaskAsOther() {
        val empty = PoseFrame(0, emptyList(), emptyList(), w, h)
        val c = CategoryBuilder.build(mask(), w, h, empty)
        assertEquals(CategoryBuilder.OTHER, at(c, 50, 100))
        assertEquals(CategoryBuilder.BG, at(c, 5, 5))
    }

    @Test fun mirrorIsInvolution() {
        val src = ByteArray(w * h) { (it % 7).toByte() }
        val twice = CategoryBuilder.mirror(CategoryBuilder.mirror(src, w, h), w, h)
        assertEquals(src.toList(), twice.toList())
    }
}
