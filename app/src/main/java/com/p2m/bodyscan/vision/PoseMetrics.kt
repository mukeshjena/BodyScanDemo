package com.p2m.bodyscan.vision

import kotlin.math.abs
import kotlin.math.atan2

/** Bounding box in normalized display coordinates (0..1). */
data class PersonBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f

    companion object {
        /** Tight box of the non-zero mask pixels, or null when the mask is empty. */
        fun fromMask(mask: PersonMask): PersonBounds? {
            val w = mask.width
            val h = mask.height
            if (w <= 0 || h <= 0 || mask.mask.size < w * h) return null
            var minX = w
            var maxX = -1
            var minY = h
            var maxY = -1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (mask.mask[row + x].toInt() != 0) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < 0) return null
            return PersonBounds(minX.toFloat() / w, minY.toFloat() / h, (maxX + 1f) / w, (maxY + 1f) / h)
        }

        /** Box of landmarks with visibility >= [minVisibility]; null if fewer than 4 qualify. */
        fun fromLandmarks(frame: PoseFrame, minVisibility: Float = 0.3f): PersonBounds? {
            if (!frame.hasPerson) return null
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var r = -Float.MAX_VALUE
            var b = -Float.MAX_VALUE
            var n = 0
            for (p in frame.image) {
                if (p.visibility < minVisibility) continue
                n++
                if (p.x < l) l = p.x
                if (p.x > r) r = p.x
                if (p.y < t) t = p.y
                if (p.y > b) b = p.y
            }
            return if (n >= 4) PersonBounds(l, t, r, b) else null
        }

        /** Mask box when available, otherwise landmark box. */
        fun of(frame: PoseFrame, mask: PersonMask?): PersonBounds? =
            (mask?.let { fromMask(it) }) ?: fromLandmarks(frame)
    }
}

/** Landmarks needed for any measurement step: head, shoulders, hips, knees, ankles. */
val REQUIRED_LANDMARKS: IntArray = intArrayOf(
    Lm.NOSE, Lm.L_SHOULDER, Lm.R_SHOULDER, Lm.L_HIP, Lm.R_HIP,
    Lm.L_KNEE, Lm.R_KNEE, Lm.L_ANKLE, Lm.R_ANKLE,
)

/** Mean image-landmark visibility over [indices]; 0 when there is no person or no indices. */
fun meanVisibility(frame: PoseFrame, indices: IntArray = REQUIRED_LANDMARKS): Float {
    if (!frame.hasPerson || indices.isEmpty()) return 0f
    var s = 0f
    for (i in indices) s += frame.image[i].visibility
    return s / indices.size
}

/** True when every required landmark has visibility >= [minVisibility]. */
fun requiredLandmarksVisible(
    frame: PoseFrame,
    minVisibility: Float = 0.6f,
    indices: IntArray = REQUIRED_LANDMARKS,
): Boolean {
    if (!frame.hasPerson) return false
    for (i in indices) if (frame.image[i].visibility < minVisibility) return false
    return true
}

/**
 * Angle in degrees (0..90) between the shoulder line and the camera plane, from world landmarks.
 * 0 = shoulders parallel to the camera (facing or back to it), 90 = side-on.
 */
fun shoulderYawDeg(frame: PoseFrame): Float {
    if (!frame.hasPerson) return 90f
    val l = frame.world[Lm.L_SHOULDER]
    val r = frame.world[Lm.R_SHOULDER]
    val dx = abs(r.x - l.x)
    val dz = abs(r.z - l.z)
    return Math.toDegrees(atan2(dz, dx).toDouble()).toFloat()
}

/** True when the person looks towards the camera: their right shoulder is at smaller camera x than the left one. */
fun isFrontSide(frame: PoseFrame): Boolean {
    if (!frame.hasPerson) return false
    return frame.world[Lm.R_SHOULDER].x < frame.world[Lm.L_SHOULDER].x
}
