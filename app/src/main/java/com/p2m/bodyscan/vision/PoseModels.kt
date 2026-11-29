package com.p2m.bodyscan.vision

/** MediaPipe pose landmark indices (33-point model). */
object Lm {
    const val NOSE = 0
    const val L_EYE = 2
    const val R_EYE = 5
    const val L_EAR = 7
    const val R_EAR = 8
    const val L_SHOULDER = 11
    const val R_SHOULDER = 12
    const val L_ELBOW = 13
    const val R_ELBOW = 14
    const val L_WRIST = 15
    const val R_WRIST = 16
    const val L_HIP = 23
    const val R_HIP = 24
    const val L_KNEE = 25
    const val R_KNEE = 26
    const val L_ANKLE = 27
    const val R_ANKLE = 28
    const val L_HEEL = 29
    const val R_HEEL = 30
    const val L_FOOT = 31
    const val R_FOOT = 32
    const val COUNT = 33
}

/** Image landmark: x,y normalized 0..1 of the upright (display-oriented) analysis frame. */
data class Landmark(val x: Float, val y: Float, val z: Float, val visibility: Float)

/** World landmark in metres, origin at hip centre, camera-space axes (x right, y down, z away from camera). */
data class WorldLandmark(val x: Float, val y: Float, val z: Float, val visibility: Float)

/** One pose detection. Empty lists mean no person found. */
data class PoseFrame(
    val timestampMs: Long,
    val image: List<Landmark>,
    val world: List<WorldLandmark>,
    val frameWidth: Int,
    val frameHeight: Int,
) {
    val hasPerson get() = image.size == Lm.COUNT && world.size == Lm.COUNT
}

/** Person mask for a frame. [mask] is width*height bytes: 0 = background, non-zero = person. */
class PersonMask(val width: Int, val height: Int, val mask: ByteArray)

/**
 * Category mask (multiclass selfie model): 0 background, 1 hair, 2 body-skin, 3 face-skin, 4 clothes, 5 others.
 * [argb] is the matching downscaled colour frame so colours can be sampled.
 */
class CategoryFrame(val width: Int, val height: Int, val category: ByteArray, val argb: IntArray)

/** Why the Position/Step quality gate currently fails. */
enum class QualityHint {
    OK, NO_PERSON, STEP_BACK, STEP_FORWARD, MOVE_LEFT, MOVE_RIGHT, SHOW_FULL_BODY, TOO_DARK, NOT_FACING_CAMERA
}
