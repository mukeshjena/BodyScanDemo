package com.p2m.bodyscan.measure

/** Final measurement output. All lengths in centimetres. Values are approximate. */
data class BodyMeasurements(
    val heightCm: Float,
    val weightKg: Float,
    val shoulderWidth: Float,
    val chest: Float,       // circumference
    val waist: Float,       // circumference
    val hip: Float,         // circumference
    val thigh: Float,       // circumference
    val inseam: Float,
    val torsoLength: Float,
    val armLength: Float,
    val confidence: Float,  // 0..1
) {
    companion object {
        /** Average adult used for "load sample person" and as fallback. */
        fun sample(heightCm: Float = 170f, weightKg: Float = 65f) = BodyMeasurements(
            heightCm, weightKg, shoulderWidth = heightCm * 0.25f, chest = heightCm * 0.54f,
            waist = heightCm * 0.46f, hip = heightCm * 0.55f, thigh = heightCm * 0.32f,
            inseam = heightCm * 0.45f, torsoLength = heightCm * 0.30f, armLength = heightCm * 0.33f,
            confidence = 1f,
        )
    }
}

/** Colours as packed ARGB ints (android.graphics.Color compatible). */
data class ColorPalette(
    val skin: Int, val hair: Int, val top: Int, val bottom: Int, val shoes: Int? = null,
    /** Inner shirt / tie colours seen in the middle of the chest (null = none visible), and whether the sleeves cover the forearms. */
    val shirt: Int? = null, val tie: Int? = null, val longSleeves: Boolean = false,
) {
    companion object {
        val DEFAULT = ColorPalette(
            skin = 0xFFD9A98A.toInt(), hair = 0xFF2B1E16.toInt(),
            top = 0xFF2F6FDE.toInt(), bottom = 0xFF2A2F3A.toInt(),
        )
    }
}
