package com.p2m.bodyscan.avatar

import com.p2m.bodyscan.measure.BodyMeasurements
import com.p2m.bodyscan.measure.ColorPalette

/**
 * The single interface between measurement and rendering. Stage A (procedural) and Stage B (GLB)
 * both consume this. Lengths and circumferences in cm.
 */
data class AvatarParams(
    val heightCm: Float = 170f,
    val shoulderWidthCm: Float = 42f,
    val chestCm: Float = 92f,
    val waistCm: Float = 78f,
    val hipCm: Float = 94f,
    val thighCm: Float = 54f,
    val armLengthCm: Float = 56f,
    val legLengthCm: Float = 78f,
    val torsoLengthCm: Float = 51f,
    val weightKg: Float = 65f,
    val gender: Float = 1f,           // 0 female .. 1 male (selects the body shape family)
    val massFactor: Float = 1f,         // 0.8..1.3 from BMI
    val colors: ColorPalette = ColorPalette.DEFAULT,
    val face: FaceAsset? = null,        // null => generic face
    val body: BodyTexture? = null,      // null => plain coloured mannequin
    val torso: com.p2m.bodyscan.measure.TorsoProfile? = null,   // null => ring model from the circumferences
    val headProfile: com.p2m.bodyscan.measure.HeadProfile? = null,   // null => skull ellipsoid + hair cap
) {
    companion object {
        fun from(m: BodyMeasurements, colors: ColorPalette, face: FaceAsset? = null, body: BodyTexture? = null, torso: com.p2m.bodyscan.measure.TorsoProfile? = null, headProfile: com.p2m.bodyscan.measure.HeadProfile? = null): AvatarParams {
            val h = m.heightCm / 100f
            val bmi = m.weightKg / (h * h)
            val mass = (1f + (bmi - 22f) * 0.015f).coerceIn(0.8f, 1.3f)
            return AvatarParams(
                heightCm = m.heightCm, shoulderWidthCm = m.shoulderWidth, chestCm = m.chest,
                waistCm = m.waist, hipCm = m.hip, thighCm = m.thigh, armLengthCm = m.armLength,
                legLengthCm = m.inseam, torsoLengthCm = m.torsoLength, massFactor = mass, weightKg = m.weightKg,
                colors = colors, face = face, body = body, torso = torso, headProfile = headProfile,
            )
        }
    }
}

/**
 * Face data produced by the face pipeline. In memory only.
 * [textureArgb]: textureSize*textureSize ARGB pixels (unwrapped face, edges feathered).
 * [meshVertices]: xyz triplets in a canonical head frame (head width = 1 unit, +z toward the viewer),
 * [meshUvs]: uv pairs (0..1), [meshIndices]: triangle indices.
 */
class FaceAsset(
    val textureSize: Int,
    val textureArgb: IntArray,
    val meshVertices: FloatArray,
    val meshUvs: FloatArray,
    val meshIndices: IntArray,
    /** Face width in pixels in the ORIGINAL source photo (0 = unknown / synthetic; treated as a close-up). */
    val sourceFaceWidthPx: Float = 0f,
) {
    fun clear() = textureArgb.fill(0)
}
