package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.core.ScanRequest
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.measure.BodyMeasurements
import com.p2m.bodyscan.measure.ColorPalette
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.TestPoses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The live scan must not record frames where the head or feet are cut off (the measurement needs the full
 * silhouette): [StepCondition.wholeBodyInFrame] gates the capture and drives the "step back" banner.
 */
class WholeBodyGateTest {
    private val w = 48
    private val h = 64

    /** A person mask covering rows [top, bottom] (inclusive) and columns 16..31. */
    private fun mask(top: Int, bottom: Int): PersonMask {
        val m = ByteArray(w * h)
        for (y in top..bottom) for (x in 16..31) m[y * w + x] = 1
        return PersonMask(w, h, m)
    }

    private fun frame(top: Float = 0.1f, bottom: Float = 0.9f, mask: PersonMask? = mask(8, 56)) =
        VisionFrame(TestPoses.standing(top = top, bottom = bottom), mask, null)

    @Test fun fullBodyWithMarginIsAccepted() {
        assertTrue(StepCondition.wholeBodyInFrame(frame()))
    }

    @Test fun noMaskFallsBackToLandmarks() {
        assertTrue(StepCondition.wholeBodyInFrame(frame(mask = null)))
    }

    @Test fun noseAtTopEdgeIsRejected() {
        // top = 0.0 puts the nose at y = 0.016 (< 0.04): the head is cut off
        assertFalse(StepCondition.wholeBodyInFrame(frame(top = 0.0f)))
    }

    @Test fun anklesAtBottomEdgeAreRejected() {
        // bottom = 1.02 puts the ankles below the 0.975 limit
        assertFalse(StepCondition.wholeBodyInFrame(frame(bottom = 1.02f)))
    }

    @Test fun maskTouchingTopRowIsRejected() {
        assertFalse(StepCondition.wholeBodyInFrame(frame(mask = mask(0, 56))))
        assertFalse(StepCondition.wholeBodyInFrame(frame(mask = mask(1, 56))))
    }

    @Test fun maskTouchingBottomRowIsRejected() {
        assertFalse(StepCondition.wholeBodyInFrame(frame(mask = mask(8, h - 1))))
        assertFalse(StepCondition.wholeBodyInFrame(frame(mask = mask(8, h - 2))))
    }

    @Test fun singleStrayPixelOnEdgeRowIsIgnored() {
        val m = mask(8, 56)
        m.mask[0] = 1   // one noisy pixel in the top row must not block the scan
        assertTrue(StepCondition.wholeBodyInFrame(frame(mask = m)))
    }

    @Test fun incompletePoseIsRejected() {
        val pose = TestPoses.standing().copy(image = emptyList())
        assertFalse(StepCondition.wholeBodyInFrame(VisionFrame(pose, null, null)))
    }

    @Test fun lowAnkleLandmarkOnlyOneFoot() {
        val pose = TestPoses.withLandmark(TestPoses.standing(), Lm.R_ANKLE, 0.55f, 0.99f)
        assertFalse(StepCondition.wholeBodyInFrame(VisionFrame(pose, null, null)))
    }

    @Test fun genderDefaultsToMaleAndTravelsWithTheOutcome() {
        assertEquals(1f, ScanRequest().gender, 0f)
        assertEquals(0f, ScanRequest(gender = 0f).gender, 0f)
        val o = ScanOutcome(com.p2m.bodyscan.core.MeasurementResult(BodyMeasurements.sample(), ColorPalette.DEFAULT), null, null, 0f)
        assertEquals(0f, o.gender, 0f)
        assertEquals(1f, ScanOutcome(o.result, null).gender, 0f)
    }
}
