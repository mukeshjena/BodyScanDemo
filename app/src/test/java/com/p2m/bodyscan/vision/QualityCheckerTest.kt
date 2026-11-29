package com.p2m.bodyscan.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityCheckerTest {
    private val checker = QualityChecker()

    @Test fun okWhenGoodPose() {
        assertEquals(QualityHint.OK, checker.check(TestPoses.standing(), null, 0.5f))
    }

    @Test fun noPerson() {
        val empty = PoseFrame(0, emptyList(), emptyList(), 480, 640)
        assertEquals(QualityHint.NO_PERSON, checker.check(empty))
    }

    @Test fun tooDarkWinsOverEverything() {
        assertEquals(QualityHint.TOO_DARK, checker.check(TestPoses.standing(), null, 0.05f))
    }

    @Test fun feetCutOffMeansStepBack() {
        val f = TestPoses.standing(top = 0.05f, bottom = 1.15f)
        assertEquals(QualityHint.STEP_BACK, checker.check(f))
    }

    @Test fun lowVisibilityAnkleMeansShowFullBody() {
        val f = TestPoses.withVisibility(TestPoses.standing(), Lm.L_ANKLE, 0.2f)
        assertEquals(QualityHint.SHOW_FULL_BODY, checker.check(f))
    }

    @Test fun smallPersonMeansStepForward() {
        val f = TestPoses.standing(top = 0.35f, bottom = 0.75f)
        assertEquals(QualityHint.STEP_FORWARD, checker.check(f))
    }

    @Test fun offCenterHints() {
        assertEquals(QualityHint.MOVE_RIGHT, checker.check(TestPoses.standing(cx = 0.3f)))
        assertEquals(QualityHint.MOVE_LEFT, checker.check(TestPoses.standing(cx = 0.7f)))
    }

    @Test fun sideOnIsNotFacing() {
        val f = TestPoses.standing(worldYawShoulderZ = 0.36f)
        assertEquals(QualityHint.NOT_FACING_CAMERA, checker.check(f))
    }

    @Test fun backToCameraIsNotFacing() {
        assertEquals(QualityHint.NOT_FACING_CAMERA, checker.check(TestPoses.standing(facingCamera = false)))
    }

    @Test fun boundsFromMask() {
        val w = 10; val h = 10
        val m = ByteArray(w * h)
        for (y in 2..7) for (x in 3..5) m[y * w + x] = 1
        val b = PersonBounds.fromMask(PersonMask(w, h, m))
        assertNotNull(b)
        assertEquals(0.3f, b!!.left, 1e-4f)
        assertEquals(0.6f, b.right, 1e-4f)
        assertEquals(0.2f, b.top, 1e-4f)
        assertEquals(0.8f, b.bottom, 1e-4f)
        assertNull(PersonBounds.fromMask(PersonMask(w, h, ByteArray(w * h))))
    }

    @Test fun boundsFromLandmarks() {
        val b = PersonBounds.fromLandmarks(TestPoses.standing(cx = 0.5f, top = 0.1f, bottom = 0.9f))
        assertNotNull(b)
        assertEquals(0.1f, b!!.top, 0.05f)
        assertEquals(0.5f, b.centerX, 0.01f)
    }

    @Test fun visibilityHelpers() {
        val f = TestPoses.standing(visibility = 0.9f)
        assertEquals(0.9f, meanVisibility(f), 1e-4f)
        assertTrue(requiredLandmarksVisible(f, 0.6f))
        assertFalse(requiredLandmarksVisible(TestPoses.withVisibility(f, Lm.L_KNEE, 0.3f), 0.6f))
        assertEquals(0f, meanVisibility(PoseFrame(0, emptyList(), emptyList(), 1, 1)), 0f)
    }
}
