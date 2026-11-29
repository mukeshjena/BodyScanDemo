package com.p2m.bodyscan.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Builds the multiclass category map (0 background, 1 hair, 2 body-skin, 3 face-skin, 4 clothes, 5 others) from a
 * binary person mask plus pose landmarks, WITHOUT a second ML model. (The dedicated multiclass segmenter crashes
 * natively on some Android 17 devices, and a single pose pass is cheaper.)
 *
 * Everything is in DISPLAY space and the landmarks must be the same frame as the mask. Pure Kotlin.
 */
object CategoryBuilder {
    const val BG: Byte = 0
    const val HAIR: Byte = 1
    const val SKIN: Byte = 2
    const val FACE: Byte = 3
    const val CLOTHES: Byte = 4
    const val OTHER: Byte = 5

    /** [person] is w*h, non-zero = person. Returns a w*h category array. */
    fun build(person: ByteArray, w: Int, h: Int, pose: PoseFrame): ByteArray {
        val out = ByteArray(w * h)
        if (!pose.hasPerson) {
            for (i in out.indices) if (person[i].toInt() != 0) out[i] = OTHER
            return out
        }
        val l = pose.image
        fun px(i: Int) = l[i].x * w
        fun py(i: Int) = l[i].y * h

        val front = isFrontSide(pose)
        val shoulderY = (py(Lm.L_SHOULDER) + py(Lm.R_SHOULDER)) / 2f
        val hipY = (py(Lm.L_HIP) + py(Lm.R_HIP)) / 2f
        val ankleY = max(py(Lm.L_ANKLE), py(Lm.R_ANKLE)).coerceAtMost(h.toFloat())
        val centerX = (px(Lm.L_SHOULDER) + px(Lm.R_SHOULDER)) / 2f
        val shoulderSpan = abs(px(Lm.L_SHOULDER) - px(Lm.R_SHOULDER)).coerceAtLeast(0.08f * w)

        val eyeY = (py(Lm.L_EYE) + py(Lm.R_EYE)) / 2f
        val noseX = px(Lm.NOSE)
        val noseY = py(Lm.NOSE)
        val d = (noseY - eyeY).coerceAtLeast(0.008f * h)           // eye -> nose-tip distance (face unit)
        val chinY = noseY + 1.8f * d
        val earSpan = abs(px(Lm.L_EAR) - px(Lm.R_EAR))
        val headHalfW = max(earSpan / 2f, 1.6f * d)
        val hairY = eyeY - 3.0f * d

        val torsoL = minOf(px(Lm.L_SHOULDER), px(Lm.R_SHOULDER), px(Lm.L_HIP), px(Lm.R_HIP)) - 0.10f * shoulderSpan
        val torsoR = maxOf(px(Lm.L_SHOULDER), px(Lm.R_SHOULDER), px(Lm.L_HIP), px(Lm.R_HIP)) + 0.10f * shoulderSpan
        val hipSpan = abs(px(Lm.L_HIP) - px(Lm.R_HIP)).coerceAtLeast(0.05f * w)
        val legL = minOf(px(Lm.L_HIP), px(Lm.R_HIP), px(Lm.L_KNEE), px(Lm.R_KNEE), px(Lm.L_ANKLE), px(Lm.R_ANKLE)) - 0.6f * hipSpan
        val legR = maxOf(px(Lm.L_HIP), px(Lm.R_HIP), px(Lm.L_KNEE), px(Lm.R_KNEE), px(Lm.L_ANKLE), px(Lm.R_ANKLE)) + 0.6f * hipSpan
        val beltY = shoulderY + 0.82f * (hipY - shoulderY)
        val shoesY = ankleY - 0.07f * max(1f, ankleY - hipY)

        val handR = 0.30f * max(
            hypot(px(Lm.L_ELBOW) - px(Lm.L_WRIST), py(Lm.L_ELBOW) - py(Lm.L_WRIST)),
            hypot(px(Lm.R_ELBOW) - px(Lm.R_WRIST), py(Lm.R_ELBOW) - py(Lm.R_WRIST)),
        ).coerceAtLeast(0.02f * h)

        fun nearHand(x: Float, y: Float): Boolean =
            hypot(x - px(Lm.L_WRIST), y - py(Lm.L_WRIST)) < handR ||
                hypot(x - px(Lm.R_WRIST), y - py(Lm.R_WRIST)) < handR

        for (y in 0 until h) {
            val fy = y + 0.5f
            val row = y * w
            for (x in 0 until w) {
                if (person[row + x].toInt() == 0) continue
                val fx = x + 0.5f
                out[row + x] = when {
                    nearHand(fx, fy) -> SKIN
                    fy < chinY && abs(fx - noseX) < 1.8f * headHalfW -> {
                        if (front) {
                            when {
                                fy < hairY -> HAIR
                                abs(fx - noseX) <= 1.05f * headHalfW -> FACE
                                fy < eyeY -> HAIR
                                else -> OTHER
                            }
                        } else HAIR
                    }
                    fy < shoulderY -> if (front && abs(fx - centerX) < 0.22f * shoulderSpan) SKIN else OTHER
                    fy < beltY -> if (fx in torsoL..torsoR) CLOTHES else OTHER
                    fy < hipY -> OTHER // belt line and the top of the trousers: would blur the shirt colour
                    fy < shoesY -> if (fx in legL..legR) CLOTHES else OTHER
                    else -> OTHER
                }
            }
        }
        return out
    }

    /** Horizontal mirror of a w*h byte plane (used to bring un-mirrored data into display space). */
    fun mirror(src: ByteArray, w: Int, h: Int): ByteArray {
        val dst = ByteArray(src.size)
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) dst[r + w - 1 - x] = src[r + x]
        }
        return dst
    }

    fun mirror(src: IntArray, w: Int, h: Int): IntArray {
        val dst = IntArray(src.size)
        for (y in 0 until h) {
            val r = y * w
            for (x in 0 until w) dst[r + w - 1 - x] = src[r + x]
        }
        return dst
    }

    /** Threshold a float probability mask into a person byte mask. */
    fun threshold(prob: FloatArray, cutoff: Float = 0.5f): ByteArray =
        ByteArray(prob.size) { if (prob[it] >= cutoff) 1 else 0 }

    @Suppress("unused")
    private fun clampMin(a: Float, b: Float) = min(a, b)
}
