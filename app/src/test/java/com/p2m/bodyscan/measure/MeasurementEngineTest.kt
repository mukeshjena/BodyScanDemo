package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.MeasurementResult
import com.p2m.bodyscan.core.ScanCapture
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.core.MeasurementCorrection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementEngineTest {
    private val engine = MeasurementEngine()

    private val average = SyntheticSpec(
        170f, 65f, chestW = 32f, chestD = 22f, waistW = 28f, waistD = 20f, hipW = 35f, hipD = 24f,
        thighW = 17f, thighD = 16f,
    )
    private val tallHeavy = SyntheticSpec(
        185f, 95f, chestW = 38f, chestD = 26f, waistW = 36f, waistD = 26f, hipW = 38f, hipD = 27f,
        thighW = 20f, thighD = 19f, skin = 0xFF8D5524.toInt(), hair = 0xFF111111.toInt(),
        top = 0xFFB22222.toInt(), bottom = 0xFF556B2F.toInt(), worldScale = 1.07f,
    )
    private val shortSlim = SyntheticSpec(
        155f, 48f, chestW = 27f, chestD = 18f, waistW = 23f, waistD = 16.5f, hipW = 32f, hipD = 21f,
        thighW = 15f, thighD = 14f, skin = 0xFFF1C27D.toInt(), hair = 0xFFC9A66B.toInt(),
        top = 0xFFEEEEEE.toInt(), bottom = 0xFF1B3A6B.toInt(), worldScale = 0.94f,
    )

    private fun compute(spec: SyntheticSpec, cap: ScanCapture = SyntheticPerson(spec).capture(), cfg: ScanConfig = ScanConfig()): MeasurementResult =
        engine.compute(cap, cfg).getOrThrow()

    private fun checkGirths(spec: SyntheticSpec, r: MeasurementResult, tol: Float = 5f) {
        val m = r.measurements
        assertEquals("chest", spec.trueChest, m.chest, tol)
        assertEquals("waist", spec.trueWaist, m.waist, tol)
        assertEquals("hip", spec.trueHip, m.hip, tol)
        assertEquals("thigh", spec.trueThigh, m.thigh, tol)
    }

    private fun checkColours(spec: SyntheticSpec, r: MeasurementResult, tol: Double = 8.0) {
        val c = r.colors
        assertTrue("skin dE", ColorMath.deltaE(c.skin, spec.skin) < tol)
        assertTrue("hair dE", ColorMath.deltaE(c.hair, spec.hair) < tol)
        assertTrue("top dE ${ColorMath.deltaE(c.top, spec.top)}", ColorMath.deltaE(c.top, spec.top) < tol)
        assertTrue("bottom dE", ColorMath.deltaE(c.bottom, spec.bottom) < tol)
    }

    @Test fun averagePerson() {
        val r = compute(average)
        checkGirths(average, r)
        checkColours(average, r)
        assertTrue(r.measurements.confidence > 0.7f)
        assertEquals(average.shoulderJoint, r.measurements.shoulderWidth, 2f)
        assertEquals(SyntheticPerson(average).legLengthCm(), r.measurements.inseam, 4f)
        assertEquals(170f, r.measurements.heightCm, 0f)
    }

    @Test fun tallHeavyPersonWithWorldScaleError() {
        val r = compute(tallHeavy)
        checkGirths(tallHeavy, r)
        checkColours(tallHeavy, r)
        // world landmarks were scaled by 1.07; reconciling with the typed height must undo it
        assertEquals(tallHeavy.shoulderJoint, r.measurements.shoulderWidth, 2.5f)
        assertEquals(SyntheticPerson(tallHeavy).legLengthCm(), r.measurements.inseam, 4f)
    }

    @Test fun shortSlimPerson() {
        val r = compute(shortSlim)
        checkGirths(shortSlim, r)
        checkColours(shortSlim, r)
    }

    @Test fun missingSideStepEstimatesDepthWithLowerConfidence() {
        val full = compute(average)
        val noSide = compute(average, SyntheticPerson(average).capture(sideFrames = 0))
        checkGirths(average, noSide, tol = 6f)
        assertTrue(noSide.measurements.confidence < full.measurements.confidence)
    }

    @Test fun patternedTopUsesDominantColour() {
        val spec = average.copy(patternedTop = true)
        val r = compute(spec)
        val a = ColorMath.deltaE(r.colors.top, spec.top)
        assertTrue("dominant (60 %) stripe colour expected, dE=$a", a < 10.0)
    }

    @Test fun armsCloseToBodyStayBounded() {
        val spec = average.copy(armAngleDeg = 6f)
        val r = compute(spec)
        assertEquals(spec.trueChest, r.measurements.chest, 7f)
        assertEquals(spec.trueWaist, r.measurements.waist, 6f)
    }

    @Test fun measurementCorrectionScalesGirths() {
        val base = compute(average)
        val corrected = compute(average, cfg = ScanConfig(measurementCorrection = MeasurementCorrection(chest = 1.1f)))
        assertEquals(base.measurements.chest * 1.1f, corrected.measurements.chest, 1.5f)
        assertEquals(base.measurements.waist, corrected.measurements.waist, 1.5f)
    }

    // ---- failures -------------------------------------------------------------------------------

    private fun mapFrames(cap: ScanCapture, f: (VisionFrame) -> VisionFrame) = ScanCapture(
        cap.heightCm, cap.weightKg,
        cap.frames.mapValues { (_, l) -> l.map { CapturedFrame(f(it.frame), it.quality) } },
    )

    private fun assertFailure(cap: ScanCapture, contains: String? = null) {
        val res = engine.compute(cap)
        assertTrue("expected failure", res.isFailure)
        val ex = res.exceptionOrNull()
        assertTrue(ex is MeasurementException)
        if (contains != null) assertTrue((ex as MeasurementException).reason, ex.reason.contains(contains, ignoreCase = true))
    }

    @Test fun lowLandmarkVisibilityFails() {
        val cap = mapFrames(SyntheticPerson(average).capture()) { vf ->
            val p = vf.pose
            VisionFrame(p.copy(image = p.image.map { it.copy(visibility = 0.2f) }), vf.mask, vf.category)
        }
        assertFailure(cap, "usable")
    }

    @Test fun noPersonFails() {
        val cap = mapFrames(SyntheticPerson(average).capture()) { vf ->
            VisionFrame(vf.pose.copy(image = emptyList(), world = emptyList()), vf.mask, vf.category)
        }
        assertFailure(cap)
    }

    @Test fun tooFewFramesFails() {
        assertFailure(SyntheticPerson(average).capture(front = 1, sideFrames = 1, back = 0, finish = 0), "usable")
    }

    @Test fun emptyFramesFail() {
        assertFailure(ScanCapture(170f, 65f, emptyMap()))
    }

    @Test fun absurdHeightOrWeightFails() {
        val cap = SyntheticPerson(average).capture()
        assertFailure(ScanCapture(60f, 65f, cap.frames), "height")
        assertFailure(ScanCapture(170f, 5f, cap.frames), "weight")
    }

    @Test fun personCutOffByFrameFails() {
        // typed height far larger than the mask-implied height is fine, but a mask touching the frame edge is not
        val cap = mapFrames(SyntheticPerson(average).capture()) { vf ->
            val m = vf.mask!!
            val bytes = m.mask.copyOf()
            for (x in 0 until m.width) bytes[(m.height - 1) * m.width + x] = 1
            for (x in 0 until m.width) bytes[(m.height - 2) * m.width + x] = 1
            for (x in 0 until m.width) bytes[(m.height - 3) * m.width + x] = 1
            VisionFrame(vf.pose, com.p2m.bodyscan.vision.PersonMask(m.width, m.height, bytes), vf.category)
        }
        assertFailure(cap)
    }

    @Test fun maskDisagreeingWithLandmarksFails() {
        // typed height does not matter for the cross-check; move the nose so the landmark height mismatches the mask
        val cap = mapFrames(SyntheticPerson(average).capture()) { vf ->
            val p = vf.pose
            VisionFrame(p.copy(image = p.image.mapIndexed { i, l -> if (i == com.p2m.bodyscan.vision.Lm.NOSE) l.copy(y = l.y + 0.25f) else l }), vf.mask, vf.category)
        }
        assertFailure(cap)
    }

    @Test fun outputsAreClampedToPlausibleRanges() {
        val r = compute(average, cfg = ScanConfig(measurementCorrection = MeasurementCorrection(chest = 5f)))
        assertTrue(r.measurements.chest <= 170f)
    }
}
