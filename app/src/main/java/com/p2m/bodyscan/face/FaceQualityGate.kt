package com.p2m.bodyscan.face

import com.p2m.bodyscan.core.FaceConfig
import kotlin.math.abs

/** Why a face capture was rejected, in the order the user should fix them. */
enum class FaceGateReason {
    NO_FACE, MULTIPLE_FACES, OUT_OF_FRAME, TOO_SMALL, HEAD_YAW, HEAD_PITCH, HEAD_ROLL,
    EYES_CLOSED, MOUTH_OPEN, TOO_BLURRY, UNEVEN_LIGHT, CLIPPED_LIGHT,
}

/** Result of the face detector on one still. [landmarks] is null when no face was found. */
class FaceAnalysis(
    val faceCount: Int,
    val landmarks: FaceLandmarks?,
    /** Blendshape scores by category name (eyeBlinkLeft, jawOpen, ...). Empty when not available. */
    val blendshapes: Map<String, Float>,
    val imageWidth: Int,
    val imageHeight: Int,
)

/** Image-derived statistics, only computed when the geometric gates already pass. */
data class FaceImageStats(val sharpness: Double, val cheekRatio: Float, val clippedFraction: Float)

data class FaceGateResult(val passed: Boolean, val reasons: List<FaceGateReason>) {
    /** The single most important thing for the user to fix. */
    val primary: FaceGateReason? get() = reasons.firstOrNull()
}

/**
 * Pure quality gate. Geometric checks first (cheap, from landmarks + blendshapes); image-statistics checks are
 * evaluated through [statsProvider] only when the geometry passes, so a caller can avoid decoding pixels needlessly.
 */
class FaceQualityGate(
    private val config: FaceConfig,
    private val maxBlink: Float = 0.65f,
    private val maxJawOpen: Float = 0.4f,
    private val maxClippedFraction: Float = 0.08f,
    private val frameMargin: Float = 0.01f,
) {
    fun evaluate(analysis: FaceAnalysis, statsProvider: () -> FaceImageStats? = { null }): FaceGateResult {
        val reasons = ArrayList<FaceGateReason>()
        if (analysis.faceCount == 0 || analysis.landmarks == null) return fail(FaceGateReason.NO_FACE)
        if (analysis.faceCount > 1) return fail(FaceGateReason.MULTIPLE_FACES)
        val lm = analysis.landmarks
        if (lm.count < FaceIdx.MESH_VERTEX_COUNT) return fail(FaceGateReason.NO_FACE)
        val w = analysis.imageWidth; val h = analysis.imageHeight

        if (!FaceMath.fullyInside(lm, frameMargin)) reasons += FaceGateReason.OUT_OF_FRAME
        if (FaceMath.faceWidthPx(lm, w, h) < config.minFaceWidthPx) reasons += FaceGateReason.TOO_SMALL
        val pose = FaceMath.headPose(lm, w, h)
        if (abs(pose.yawDeg) > config.maxAngleDeg) reasons += FaceGateReason.HEAD_YAW
        if (abs(pose.pitchDeg) > config.maxAngleDeg) reasons += FaceGateReason.HEAD_PITCH
        if (abs(pose.rollDeg) > config.maxRollDeg) reasons += FaceGateReason.HEAD_ROLL
        val bs = analysis.blendshapes
        if ((bs["eyeBlinkLeft"] ?: 0f) > maxBlink || (bs["eyeBlinkRight"] ?: 0f) > maxBlink) reasons += FaceGateReason.EYES_CLOSED
        if ((bs["jawOpen"] ?: 0f) > maxJawOpen) reasons += FaceGateReason.MOUTH_OPEN

        if (reasons.isEmpty()) {
            val s = statsProvider()
            if (s != null) {
                if (s.sharpness < config.minSharpness) reasons += FaceGateReason.TOO_BLURRY
                if (s.cheekRatio > config.maxCheekBrightnessRatio) reasons += FaceGateReason.UNEVEN_LIGHT
                if (s.clippedFraction > maxClippedFraction) reasons += FaceGateReason.CLIPPED_LIGHT
            }
        }
        return FaceGateResult(reasons.isEmpty(), reasons)
    }

    private fun fail(r: FaceGateReason) = FaceGateResult(false, listOf(r))

    companion object {
        /** Pixel statistics from an ARGB image (the crop passed to the gate) and the landmarks relative to it. */
        fun computeStats(argb: IntArray, w: Int, h: Int, lm: FaceLandmarks): FaceImageStats {
            val b = FaceMath.boundsPx(lm, w, h)
            // Normalise the face to 256 px wide so the sharpness threshold does not depend on capture distance.
            val (luma, lh) = FaceMath.cropLuma(argb, w, h, b[0], b[1], b[2], b[3], 256)
            return FaceImageStats(
                sharpness = FaceMath.laplacianVariance(luma, 256, lh),
                cheekRatio = FaceMath.cheekBrightnessRatio(argb, w, h, lm),
                clippedFraction = FaceMath.clippedFraction(luma),
            )
        }
    }
}
