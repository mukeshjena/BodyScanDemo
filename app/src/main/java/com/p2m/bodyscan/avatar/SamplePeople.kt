package com.p2m.bodyscan.avatar

import androidx.annotation.StringRes
import com.p2m.bodyscan.R
import com.p2m.bodyscan.measure.ColorPalette

/** A preset person for the dev sliders screen and for designing the result screen without scanning. */
class SamplePerson(@StringRes val nameRes: Int, val params: AvatarParams)

object SamplePeople {
    val all: List<SamplePerson> = listOf(
        SamplePerson(
            R.string.res_sample_average,
            AvatarParams(colors = ColorPalette.DEFAULT),
        ),
        SamplePerson(
            R.string.res_sample_tall_slim,
            AvatarParams(
                heightCm = 188f, shoulderWidthCm = 44f, chestCm = 90f, waistCm = 74f, hipCm = 92f, thighCm = 52f,
                armLengthCm = 62f, legLengthCm = 92f, torsoLengthCm = 55f, massFactor = 0.88f,
                colors = ColorPalette(0xFFF1C9A8.toInt(), 0xFFC9A25B.toInt(), 0xFFC0392B.toInt(), 0xFF3B5B8C.toInt()),
            ),
        ),
        SamplePerson(
            R.string.res_sample_heavy,
            AvatarParams(
                heightCm = 176f, shoulderWidthCm = 50f, chestCm = 124f, waistCm = 118f, hipCm = 120f, thighCm = 70f,
                armLengthCm = 60f, legLengthCm = 80f, torsoLengthCm = 58f, massFactor = 1.28f,
                colors = ColorPalette(0xFF7A4B2E.toInt(), 0xFF15110E.toInt(), 0xFF2E7D4F.toInt(), 0xFF8B7B5C.toInt()),
            ),
        ),
        SamplePerson(
            R.string.res_sample_short,
            AvatarParams(
                heightCm = 156f, shoulderWidthCm = 36f, chestCm = 86f, waistCm = 70f, hipCm = 92f, thighCm = 52f,
                armLengthCm = 50f, legLengthCm = 70f, torsoLengthCm = 46f, massFactor = 1.0f,
                colors = ColorPalette(0xFFC68642.toInt(), 0xFF7A3B1E.toInt(), 0xFFF2B33D.toInt(), 0xFF1F2430.toInt()),
            ),
        ),
        SamplePerson(
            R.string.res_sample_athletic,
            AvatarParams(
                heightCm = 180f, shoulderWidthCm = 48f, chestCm = 106f, waistCm = 82f, hipCm = 98f, thighCm = 60f,
                armLengthCm = 60f, legLengthCm = 84f, torsoLengthCm = 54f, massFactor = 1.08f,
                colors = ColorPalette(0xFFE0AC69.toInt(), 0xFF3B2A1A.toInt(), 0xFF0F9D9D.toInt(), 0xFF4A4F5C.toInt()),
            ),
        ),
    )
}
