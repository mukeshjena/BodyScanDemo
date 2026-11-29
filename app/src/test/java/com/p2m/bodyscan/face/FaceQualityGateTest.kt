package com.p2m.bodyscan.face

import com.p2m.bodyscan.core.FaceConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FaceQualityGateTest {
    private val w = 4000
    private val h = 3000
    private val gate = FaceQualityGate(FaceConfig())
    private val goodStats = FaceImageStats(sharpness = 200.0, cheekRatio = 1.1f, clippedFraction = 0.01f)

    private fun eval(
        lm: FaceLandmarks?, count: Int = 1, shapes: Map<String, Float> = emptyMap(), stats: FaceImageStats? = goodStats,
    ) = gate.evaluate(FaceTestFixtures.analysis(w, h, lm, count, shapes)) { stats }

    private fun frontal(widthFrac: Float = 0.2f) = FaceTestFixtures.landmarks(w, h, widthFrac)

    @Test fun frontalGoodFacePasses() {
        val r = eval(frontal())
        assertTrue(r.reasons.toString(), r.passed)
    }

    @Test fun headPoseRecoversAngles() {
        val yaw = FaceMath.headPose(FaceTestFixtures.landmarks(w, h, 0.2f, yawDeg = 20f), w, h)
        assertEquals(20f, abs(yaw.yawDeg), 1.5f)
        val pitch = FaceMath.headPose(FaceTestFixtures.landmarks(w, h, 0.2f, pitchDeg = -10f), w, h)
        assertEquals(10f, abs(pitch.pitchDeg), 1.5f)
        val roll = FaceMath.headPose(FaceTestFixtures.landmarks(w, h, 0.2f, rollDeg = 5f), w, h)
        assertEquals(5f, abs(roll.rollDeg), 1.0f)
        val f = FaceMath.headPose(frontal(), w, h)
        assertTrue(FaceMath.maxAbsAngle(f) < 1.5f)
    }

    @Test fun angledHeadsFail() {
        assertEquals(listOf(FaceGateReason.HEAD_YAW), eval(FaceTestFixtures.landmarks(w, h, 0.2f, yawDeg = 28f)).reasons)
        assertEquals(listOf(FaceGateReason.HEAD_PITCH), eval(FaceTestFixtures.landmarks(w, h, 0.2f, pitchDeg = 28f)).reasons)
        assertEquals(listOf(FaceGateReason.HEAD_ROLL), eval(FaceTestFixtures.landmarks(w, h, 0.2f, rollDeg = 40f)).reasons)
    }

    @Test fun smallFaceFails() {
        val r = eval(frontal(0.05f)) // 200 px wide
        assertTrue(FaceGateReason.TOO_SMALL in r.reasons)
        assertFalse(r.passed)
    }

    @Test fun faceOutsideFrameFails() {
        val r = eval(FaceTestFixtures.landmarks(w, h, 0.9f)) // taller than the frame
        assertTrue(FaceGateReason.OUT_OF_FRAME in r.reasons)
    }

    @Test fun noFaceAndMultipleFaces() {
        assertEquals(listOf(FaceGateReason.NO_FACE), eval(null, count = 0).reasons)
        assertEquals(listOf(FaceGateReason.MULTIPLE_FACES), eval(frontal(), count = 2).reasons)
    }

    @Test fun blendshapeGates() {
        assertEquals(listOf(FaceGateReason.EYES_CLOSED), eval(frontal(), shapes = mapOf("eyeBlinkLeft" to 0.9f)).reasons)
        assertEquals(listOf(FaceGateReason.MOUTH_OPEN), eval(frontal(), shapes = mapOf("jawOpen" to 0.6f)).reasons)
        assertTrue(eval(frontal(), shapes = mapOf("eyeBlinkLeft" to 0.1f, "jawOpen" to 0.05f)).passed)
    }

    @Test fun imageStatsGates() {
        assertEquals(listOf(FaceGateReason.TOO_BLURRY), eval(frontal(), stats = goodStats.copy(sharpness = 10.0)).reasons)
        assertEquals(listOf(FaceGateReason.UNEVEN_LIGHT), eval(frontal(), stats = goodStats.copy(cheekRatio = 1.8f)).reasons)
        assertEquals(listOf(FaceGateReason.CLIPPED_LIGHT), eval(frontal(), stats = goodStats.copy(clippedFraction = 0.3f)).reasons)
    }

    @Test fun statsAreNotComputedWhenGeometryFails() {
        var called = false
        gate.evaluate(FaceTestFixtures.analysis(w, h, FaceTestFixtures.landmarks(w, h, 0.2f, yawDeg = 30f))) { called = true; goodStats }
        assertFalse(called)
    }

    @Test fun laplacianVarianceSeparatesSharpFromFlatAndBlurred() {
        val n = 64
        val flat = FloatArray(n * n) { 128f }
        val checker = FloatArray(n * n) { if (((it % n) / 4 + (it / n) / 4) % 2 == 0) 40f else 220f }
        val blurred = FloatArray(n * n) { i -> // horizontal ramp: smooth, no second derivative
            ((i % n) * 4).toFloat()
        }
        assertEquals(0.0, FaceMath.laplacianVariance(flat, n, n), 1e-9)
        assertEquals(0.0, FaceMath.laplacianVariance(blurred, n, n), 1e-6)
        assertTrue(FaceMath.laplacianVariance(checker, n, n) > 1000.0)
    }

    @Test fun cheekRatioDetectsSideLighting() {
        val iw = 400; val ih = 300
        val lm = FaceTestFixtures.landmarks(iw, ih, 0.5f)
        val even = IntArray(iw * ih) { 0xFF808080.toInt() }
        assertEquals(1f, FaceMath.cheekBrightnessRatio(even, iw, ih, lm), 0.01f)
        val side = IntArray(iw * ih) { if (it % iw < iw / 2) 0xFFC8C8C8.toInt() else 0xFF646464.toInt() }
        assertEquals(2f, FaceMath.cheekBrightnessRatio(side, iw, ih, lm), 0.1f)
    }

    @Test fun clippedFraction() {
        assertEquals(0.5f, FaceMath.clippedFraction(floatArrayOf(255f, 255f, 100f, 100f)), 1e-6f)
    }

    @Test fun computeStatsOnSyntheticImage() {
        val iw = 400; val ih = 300
        val lm = FaceTestFixtures.landmarks(iw, ih, 0.5f)
        val flat = IntArray(iw * ih) { 0xFF808080.toInt() }
        val s = FaceQualityGate.computeStats(flat, iw, ih, lm)
        assertEquals(0.0, s.sharpness, 1e-6)
        assertEquals(1f, s.cheekRatio, 0.01f)
    }
}
