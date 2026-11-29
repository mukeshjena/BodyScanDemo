package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.vision.Landmark
import com.p2m.bodyscan.vision.Lm

/**
 * Immutable "condition held continuously for [stableMillis]" detector. A dropout shorter than [graceMillis]
 * (one or two missed frames) does not reset the hold.
 */
data class StablePoseDetector(
    val stableMillis: Long,
    val graceMillis: Long = 250,
    private val holdStartMs: Long = NONE,
    private val lastMetMs: Long = NONE,
) {
    fun update(nowMs: Long, met: Boolean): StablePoseDetector = when {
        met -> copy(holdStartMs = if (holdStartMs == NONE) nowMs else holdStartMs, lastMetMs = nowMs)
        holdStartMs != NONE && nowMs - lastMetMs <= graceMillis -> this
        else -> copy(holdStartMs = NONE, lastMetMs = NONE)
    }

    val isHolding: Boolean get() = holdStartMs != NONE

    fun heldMillis(nowMs: Long): Long = if (holdStartMs == NONE) 0 else (lastMetMs.coerceAtLeast(holdStartMs) - holdStartMs).coerceAtLeast(0)

    fun isStable(nowMs: Long): Boolean = isHolding && heldMillis(nowMs) >= stableMillis

    fun progress(nowMs: Long): Float =
        if (stableMillis <= 0) 1f else (heldMillis(nowMs).toFloat() / stableMillis).coerceIn(0f, 1f)

    companion object { private const val NONE = Long.MIN_VALUE }
}

/** Per-step capture conditions (pure). */
object StepCondition {
    private val REQUIRED = intArrayOf(
        Lm.L_SHOULDER, Lm.R_SHOULDER, Lm.L_HIP, Lm.R_HIP, Lm.L_KNEE, Lm.R_KNEE, Lm.L_ANKLE, Lm.R_ANKLE,
    )

    fun meanVisibility(image: List<Landmark>): Float {
        if (image.size < Lm.COUNT) return 0f
        return REQUIRED.map { image[it].visibility }.average().toFloat()
    }

    fun angleOk(type: ScanStepType, yawDeg: Float, config: ScanConfig): Boolean = when (type) {
        ScanStepType.FRONT -> AngleMath.angularDistance(yawDeg, 0f) < config.frontMaxAngleDeg
        ScanStepType.FRONT_FINISH -> AngleMath.angularDistance(yawDeg, 0f) < config.finishMaxAngleDeg
        ScanStepType.SIDE -> AngleMath.inRange(yawDeg, config.sideAngleRangeDeg)
        ScanStepType.BACK -> AngleMath.inRange(yawDeg, config.backAngleRangeDeg)
        ScanStepType.FACE -> false
    }

    /**
     * True when the whole body (head to feet) is inside the frame with a margin: the nose is not at the top edge, an
     * ankle is not at the bottom edge, and the person mask does not touch the top or bottom rows. Frames that fail this
     * cannot be measured (the height scale needs the full silhouette), so they must not be captured.
     */
    fun wholeBodyInFrame(frame: com.p2m.bodyscan.core.VisionFrame): Boolean {
        val im = frame.pose.image
        if (im.size < Lm.COUNT) return false
        if (im[Lm.NOSE].y < 0.04f) return false
        if (maxOf(im[Lm.L_ANKLE].y, im[Lm.R_ANKLE].y) > 0.975f) return false
        val m = frame.mask ?: return true
        val w = m.width; val h = m.height
        if (w <= 0 || m.mask.size < w * h) return true
        for (row in intArrayOf(0, 1, h - 2, h - 1)) {
            var n = 0
            for (x in 0 until w) if (m.mask[row * w + x].toInt() != 0) n++
            if (n >= 2) return false
        }
        return true
    }

    fun isMet(type: ScanStepType, yawDeg: Float?, meanVisibility: Float, config: ScanConfig): Boolean =
        yawDeg != null && meanVisibility >= config.minLandmarkVisibility && angleOk(type, yawDeg, config)
}
