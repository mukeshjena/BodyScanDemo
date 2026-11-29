package com.p2m.bodyscan.vision

import com.p2m.bodyscan.core.ScanConfig

/** Tunables for [QualityChecker]. Image coordinates are normalized 0..1. */
data class QualityParams(
    val edgeMargin: Float = 0.02f,
    val minBodyHeight: Float = 0.55f,
    val maxBodyHeight: Float = 0.97f,
    val centerTolerance: Float = 0.14f,
    val maxFacingYawDeg: Float = 30f,
    val minLuma: Float = 0.16f,       // mean luma 0..1
)

/** Decides why the current frame is (not) good enough to start. Pure Kotlin. */
class QualityChecker(
    private val minVisibility: Float = ScanConfig().minLandmarkVisibility,
    private val params: QualityParams = QualityParams(),
) {
    /** @param meanLuma mean brightness 0..1 of the frame, or null when unknown. */
    fun check(pose: PoseFrame, mask: PersonMask? = null, meanLuma: Float? = null): QualityHint {
        if (meanLuma != null && meanLuma < params.minLuma) return QualityHint.TOO_DARK
        if (!pose.hasPerson) return QualityHint.NO_PERSON

        val m = params.edgeMargin
        val head = pose.image[Lm.NOSE]
        val feet = listOf(pose.image[Lm.L_ANKLE], pose.image[Lm.R_ANKLE])
        val headOk = head.visibility >= minVisibility && head.y >= m && head.x in m..(1f - m)
        val feetOk = feet.all { it.visibility >= minVisibility && it.y <= 1f - m && it.x in m..(1f - m) }
        val bounds = PersonBounds.of(pose, mask)

        if (!headOk || !feetOk) {
            val tall = bounds != null && bounds.height >= params.maxBodyHeight - 0.05f
            val cutByEdge = head.y < m || feet.any { it.y > 1f - m }
            return if (tall || cutByEdge) QualityHint.STEP_BACK else QualityHint.SHOW_FULL_BODY
        }
        if (!requiredLandmarksVisible(pose, minVisibility)) return QualityHint.SHOW_FULL_BODY

        if (bounds != null) {
            if (bounds.height > params.maxBodyHeight) return QualityHint.STEP_BACK
            if (bounds.height < params.minBodyHeight) return QualityHint.STEP_FORWARD
            // Display space is mirrored like a mirror: MOVE_RIGHT = towards the right edge of the screen.
            val dx = bounds.centerX - 0.5f
            if (dx < -params.centerTolerance) return QualityHint.MOVE_RIGHT
            if (dx > params.centerTolerance) return QualityHint.MOVE_LEFT
        }
        if (!isFrontSide(pose) || shoulderYawDeg(pose) > params.maxFacingYawDeg) return QualityHint.NOT_FACING_CAMERA
        return QualityHint.OK
    }
}
