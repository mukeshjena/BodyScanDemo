package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.WorldLandmark
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** World pose of a person whose body yaw is [yawDeg] (0 = facing camera, 90 = turned to own right). */
fun scanWorldPose(
    yawDeg: Float,
    noseVis: Float = 0.99f,
    noseFront: Boolean = true,
    shoulderVis: Float = 0.99f,
): List<WorldLandmark> {
    val rad = Math.toRadians(yawDeg.toDouble())
    // shoulder vector R-L = (dx, dz) with yaw = atan2(dz, -dx)
    val dx = (-0.4 * cos(rad)).toFloat()
    val dz = (0.4 * sin(rad)).toFloat()
    val list = MutableList(Lm.COUNT) { WorldLandmark(0f, 0f, 0f, 0.9f) }
    list[Lm.L_SHOULDER] = WorldLandmark(-dx / 2, -0.5f, -dz / 2, shoulderVis)
    list[Lm.R_SHOULDER] = WorldLandmark(dx / 2, -0.5f, dz / 2, shoulderVis)
    list[Lm.NOSE] = WorldLandmark(0f, -0.65f, if (noseFront) -0.12f else 0.12f, noseVis)
    return list
}

class AngleMathTest {
    private fun assertAngle(expected: Float, actual: Float?, tol: Float = 1f) {
        assertNotNull(actual)
        assertTrue("expected $expected got $actual", AngleMath.angularDistance(expected, actual!!) <= tol)
    }

    @Test fun frontIsZero() = assertAngle(0f, AngleMath.yawDeg(scanWorldPose(0f)))
    @Test fun sideRightIsNinety() = assertAngle(90f, AngleMath.yawDeg(scanWorldPose(90f)))
    @Test fun backIsOneEighty() =
        assertAngle(180f, AngleMath.yawDeg(scanWorldPose(180f, noseVis = 0.1f, noseFront = false)))
    @Test fun leftIs270() = assertAngle(270f, AngleMath.yawDeg(scanWorldPose(270f)))

    @Test fun swappedLabelsFrontIsFixed() {
        // Shoulders read as back (180) but the nose is clearly visible and in front: must resolve to front.
        assertAngle(0f, AngleMath.yawDeg(scanWorldPose(180f, noseVis = 0.99f, noseFront = true)))
    }

    @Test fun swappedLabelsBackIsFixed() {
        assertAngle(180f, AngleMath.yawDeg(scanWorldPose(0f, noseVis = 0.05f, noseFront = false)))
    }

    @Test fun wrapHelpers() {
        assertEquals(2f, AngleMath.wrapDiff(1f, 359f), 1e-4f)
        assertEquals(-2f, AngleMath.wrapDiff(359f, 1f), 1e-4f)
        assertEquals(180f, abs(AngleMath.wrapDiff(0f, 180f)), 1e-4f)
        assertEquals(350f, AngleMath.normalize360(-10f), 1e-4f)
        assertEquals(0f, AngleMath.normalize360(720f), 1e-4f)
    }

    @Test fun lowShoulderVisibilityGivesNull() {
        assertEquals(null, AngleMath.yawDeg(scanWorldPose(0f, shoulderVis = 0.1f)))
    }

    @Test fun smootherHandlesWraparound() {
        val s = AngleSmoother()
        var out = 0f
        var t = 0.0
        for (a in listOf(358f, 359f, 0f, 1f, 2f, 1f, 359f, 358f)) { out = s.update(t, a); t += 0.033 }
        assertTrue("stays near 0 across wrap, got $out", AngleMath.angularDistance(out, 0f) < 5f)
    }

    @Test fun oneEuroReducesJitter() {
        val f = ScalarOneEuro()
        var t = 0.0
        var maxDev = 0.0
        for (i in 0 until 100) {
            val out = f.filter(t, 90.0 + if (i % 2 == 0) 3.0 else -3.0); t += 0.033
            if (i > 20) maxDev = maxOf(maxDev, abs(out - 90.0))
        }
        assertTrue(maxDev < 2.0)
    }

    @Test fun stepConditions() {
        val c = ScanConfig()
        assertTrue(StepCondition.angleOk(ScanStepType.FRONT, 358f, c))
        assertTrue(!StepCondition.angleOk(ScanStepType.FRONT, 20f, c))
        assertTrue(StepCondition.angleOk(ScanStepType.SIDE, 90f, c))
        assertTrue(!StepCondition.angleOk(ScanStepType.SIDE, 270f, c))
        assertTrue(StepCondition.angleOk(ScanStepType.BACK, 185f, c))
        assertTrue(StepCondition.angleOk(ScanStepType.FRONT_FINISH, 12f, c))
        assertTrue(!StepCondition.isMet(ScanStepType.FRONT, 0f, 0.3f, c))
        assertTrue(!StepCondition.isMet(ScanStepType.FRONT, null, 0.9f, c))
    }
}
