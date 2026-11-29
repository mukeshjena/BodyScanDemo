package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.Landmark
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.PoseFrame
import com.p2m.bodyscan.vision.WorldLandmark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class CircumferenceTest {
    @Test fun circleIsTwoPiR() = assertEquals(2 * PI.toFloat() * 10f, Circumference.ellipse(20f, 20f), 0.01f)

    @Test fun ellipseMatchesReference() = assertEquals(96.88f, Circumference.ellipse(40f, 20f), 0.1f)

    @Test fun symmetricInWidthAndDepth() =
        assertEquals(Circumference.ellipse(32f, 22f), Circumference.ellipse(22f, 32f), 1e-4f)

    @Test fun degenerateIsZero() = assertEquals(0f, Circumference.ellipse(0f, 10f), 0f)

    @Test fun massFactorIsGentleAndMonotonic() {
        assertEquals(1f, Circumference.bodyMassFactor(100f * 1.7f, 22f * 1.7f * 1.7f), 1e-3f)
        assertTrue(Circumference.bodyMassFactor(170f, 110f) > Circumference.bodyMassFactor(170f, 70f))
        assertEquals(1.03f, Circumference.bodyMassFactor(170f, 200f), 0f)
        assertEquals(0.97f, Circumference.bodyMassFactor(170f, 10f), 0f)
    }
}

class ColorMathTest {
    @Test fun whiteAndBlack() {
        val w = ColorMath.argbToLab(0xFFFFFFFF.toInt())
        assertEquals(100.0, w[0], 0.1); assertEquals(0.0, w[1], 0.1); assertEquals(0.0, w[2], 0.1)
        assertEquals(0.0, ColorMath.argbToLab(0xFF000000.toInt())[0], 0.01)
    }

    @Test fun pureRedMatchesReference() {
        val l = ColorMath.argbToLab(0xFFFF0000.toInt())
        assertEquals(53.24, l[0], 0.3); assertEquals(80.09, l[1], 0.4); assertEquals(67.20, l[2], 0.4)
    }

    @Test fun roundTripWithinOneLevel() {
        for (c in listOf(0xFFD9A98A, 0xFF2B1E16, 0xFF2F6FDE, 0xFF808080, 0xFFFFFFFF, 0xFF00FF00, 0xFF123456)) {
            val argb = c.toInt()
            val l = ColorMath.argbToLab(argb)
            val back = ColorMath.labToArgb(l[0], l[1], l[2])
            for (shift in intArrayOf(16, 8, 0))
                assertEquals(((argb shr shift) and 0xFF).toDouble(), ((back shr shift) and 0xFF).toDouble(), 1.0)
        }
    }

    @Test fun deltaEIsZeroForSameColourAndGrowsWithDistance() {
        assertEquals(0.0, ColorMath.deltaE(0xFF336699.toInt(), 0xFF336699.toInt()), 1e-9)
        assertTrue(ColorMath.deltaE(0xFF336699.toInt(), 0xFF3366AA.toInt()) < ColorMath.deltaE(0xFF336699.toInt(), 0xFFAA6633.toInt()))
    }
}

class StatsTest {
    @Test fun median() {
        assertEquals(3f, Stats.median(listOf(5f, 1f, 3f)), 0f)
        assertEquals(2.5f, Stats.median(listOf(4f, 1f, 3f, 2f)), 0f)
        assertTrue(Stats.median(emptyList()).isNaN())
    }

    @Test fun cv() {
        assertEquals(0f, Stats.cv(listOf(2f, 2f, 2f)), 1e-6f)
        assertTrue(Stats.cv(listOf(1f, 3f)) > 0.4f)
    }
}

class ColorSamplerUnitTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun trimsHighlightsAndShadows() {
        val base = rgb(200, 120, 90)
        val px = IntArray(1000) { i ->
            when {
                i % 10 == 0 -> rgb(255, 255, 255)   // 10 % highlights
                i % 10 == 1 -> rgb(5, 5, 5)         // 10 % shadows
                else -> base
            }
        }
        assertTrue(ColorMath.deltaE(ColorSampler.representative(px, false)!!, base) < 2.0)
    }

    @Test fun patternedSamplePicksDominantColour() {
        val red = rgb(200, 30, 30); val green = rgb(30, 160, 60); val blue = rgb(40, 40, 200)
        val px = IntArray(1200) { i -> when { i % 12 < 5 -> red; i % 12 < 9 -> green; else -> blue } }
        val out = ColorSampler.representative(px, allowDominant = true)!!
        val nearest = listOf(red, green, blue).minByOrNull { ColorMath.deltaE(out, it) }!!
        assertTrue(ColorMath.deltaE(out, nearest) < 6.0)
    }

    @Test fun tooFewPixelsGivesNull() = assertNull(ColorSampler.representative(IntArray(10) { rgb(1, 2, 3) }, true))

    @Test fun noCategoryDataFallsBackToDefaultPalette() {
        assertEquals(ColorPalette.DEFAULT, ColorSampler.sample(emptyMap()))
    }

    @Test fun samplesSplitAtHipLine() {
        val w = 40; val h = 100
        val cat = ByteArray(w * h) { 4 }
        val top = rgb(20, 90, 200); val bottom = rgb(60, 60, 60)
        val argb = IntArray(w * h) { i -> if (i / w < 50) top else bottom }
        val lm = List(Lm.COUNT) { Landmark(0.5f, 0.5f, 0f, 1f) }   // hips at y = 0.5
        val pose = PoseFrame(0, lm, List(Lm.COUNT) { WorldLandmark(0f, 0f, 0f, 1f) }, w, h)
        val vf = VisionFrame(pose, null, CategoryFrame(w, h, cat, argb))
        val p = ColorSampler.sample(mapOf(ScanStepType.FRONT to listOf(CapturedFrame(vf, 1f))))
        assertTrue(ColorMath.deltaE(p.top, top) < 3.0)
        assertTrue(ColorMath.deltaE(p.bottom, bottom) < 3.0)
        assertEquals(ColorPalette.DEFAULT.skin, p.skin)
    }
}

class SilhouetteTest {
    private fun sil(w: Int, h: Int, f: (Int, Int) -> Boolean) =
        Silhouette(w, h, ByteArray(w * h) { if (f(it % w, it / w)) 1 else 0 })

    @Test fun runContainingSeedAndGaps() {
        val s = sil(50, 5) { x, _ -> x in 10..19 || x in 22..30 || x in 40..45 }
        assertEquals(Silhouette.Run(10, 31), s.runContaining(2, 15, 3, gapTolerance = 2))   // 2-px gap bridged
        assertEquals(Silhouette.Run(10, 20), s.runContaining(2, 15, 3, gapTolerance = 1))
        assertEquals(Silhouette.Run(40, 46), s.runContaining(2, 38, 3, gapTolerance = 1))   // nearest set pixel as seed
        assertNull(s.runContaining(2, 33, 2))
        assertEquals(21, s.largestRun(2, gapTolerance = 2)!!.length)
    }

    @Test fun verticalExtentIgnoresSpeckle() {
        val s = sil(40, 100) { x, y -> (y in 20..89 && x in 10..30) || (y == 3 && x == 5) || (y == 4 && x == 5) }
        assertEquals(20..89, s.verticalExtent(minRowPixels = 2, consecutive = 3))
        assertNull(sil(10, 10) { _, _ -> false }.verticalExtent())
    }

    @Test fun extentIsClampedAboutCentre() {
        val s = sil(100, 40) { x, _ -> x in 20..79 }
        val free = RowMeasure.extentAt(s, 20f, 50f)!!
        assertEquals(60f, free.widthPx, 0.01f); assertTrue(!free.clamped)
        val clamped = RowMeasure.extentAt(s, 20f, 50f, maxWidthPx = 40f)!!
        assertEquals(40f, clamped.widthPx, 0.01f); assertTrue(clamped.clamped)
        assertEquals(30f, RowMeasure.extentAt(s, 20f, 50f, clipRight = 50f)!!.widthPx, 0.01f)
    }
}

class CalibrationTest {
    /** Rectangle person rows 50..449 (400 px) in a 200x480 frame, landmarks placed at standard height ratios. */
    private fun frame(noseShiftPx: Float = 0f): CapturedFrame {
        val w = 200; val h = 480
        val mask = ByteArray(w * h) { if (it / w in 50..449 && it % w in 70..130) 1 else 0 }
        fun y(frac: Float) = (449f - frac * 400f) / h
        val lm = MutableList(Lm.COUNT) { Landmark(0.5f, y(0.5f), 0f, 0.95f) }
        lm[Lm.NOSE] = Landmark(0.5f, y(0.925f) + noseShiftPx / h, 0f, 0.95f)
        lm[Lm.L_SHOULDER] = Landmark(0.42f, y(0.818f), 0f, 0.95f); lm[Lm.R_SHOULDER] = Landmark(0.58f, y(0.818f), 0f, 0.95f)
        lm[Lm.L_HIP] = Landmark(0.45f, y(0.53f), 0f, 0.95f); lm[Lm.R_HIP] = Landmark(0.55f, y(0.53f), 0f, 0.95f)
        lm[Lm.L_KNEE] = Landmark(0.45f, y(0.285f), 0f, 0.95f); lm[Lm.R_KNEE] = Landmark(0.55f, y(0.285f), 0f, 0.95f)
        lm[Lm.L_ANKLE] = Landmark(0.45f, y(0.04f), 0f, 0.95f); lm[Lm.R_ANKLE] = Landmark(0.55f, y(0.04f), 0f, 0.95f)
        val pose = PoseFrame(0, lm, List(Lm.COUNT) { WorldLandmark(0f, 0f, 0f, 0.95f) }, w, h)
        return CapturedFrame(VisionFrame(pose, PersonMask(w, h, mask), null), 1f)
    }

    @Test fun cmPerPxIsHeightOverMaskHeight() {
        val a = FrameAnalyzer.analyse(frame(), 200f, ScanConfig(), lateral = false)
        assertNotNull(a.geo)
        assertEquals(0.5f, a.geo!!.cmPerPx, 1e-4f)
    }

    @Test fun landmarkMismatchIsRejected() {
        val a = FrameAnalyzer.analyse(frame(noseShiftPx = 120f), 200f, ScanConfig(), lateral = false)
        assertNull(a.geo)
        assertTrue(a.rejection!!.contains("landmarks"))
    }
}
