package com.p2m.bodyscan.avatar

import com.p2m.bodyscan.measure.ColorPalette
import kotlin.math.roundToInt

/** Pure ARGB helpers and the derived colours of the mannequin (shoes, lips, eyes). */
object AvatarColors {
    private const val EYE_WHITE = 0xFFF2EFEA.toInt()
    private const val LIP_TINT = 0xFFB04050.toInt()
    private const val SHOE_LIGHT = 0xFFE9EAEE.toInt()
    private const val SHOE_DARK = 0xFF23252B.toInt()

    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun ch(shift: Int): Int {
            val x = (a ushr shift) and 0xFF
            val y = (b ushr shift) and 0xFF
            return (x + (y - x) * k).roundToInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    fun luminance(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    fun darker(argb: Int, amount: Float) = mix(argb, 0xFF000000.toInt(), amount)

    fun shoes(p: ColorPalette): Int = p.shoes ?: if (luminance(p.bottom) < 0.35f) SHOE_LIGHT else SHOE_DARK

    fun colorOf(m: PartMaterial, p: ColorPalette): Int = when (m) {
        PartMaterial.SKIN -> p.skin
        PartMaterial.HAIR -> p.hair
        PartMaterial.TOP -> p.top
        PartMaterial.BOTTOM -> p.bottom
        PartMaterial.SHOES -> shoes(p)
        PartMaterial.EYE_WHITE -> EYE_WHITE
        PartMaterial.IRIS -> mix(darker(p.hair, 0.25f), 0xFF4A3322.toInt(), 0.4f)
        PartMaterial.BROW -> darker(p.hair, 0.1f)
        PartMaterial.LIPS -> mix(p.skin, LIP_TINT, 0.45f)
        PartMaterial.SHIRT -> p.shirt ?: p.top
        PartMaterial.TIE -> p.tie ?: p.top
        PartMaterial.PHOTO -> p.skin
    }

    /** Surface roughness per material (matte cloth, glossier shoes and eyes). */
    fun roughnessOf(m: PartMaterial): Float = when (m) {
        PartMaterial.SKIN -> 0.62f
        PartMaterial.HAIR -> 0.50f
        PartMaterial.TOP, PartMaterial.BOTTOM -> 0.88f
        PartMaterial.SHOES -> 0.55f
        PartMaterial.EYE_WHITE -> 0.28f
        PartMaterial.IRIS -> 0.20f
        PartMaterial.BROW -> 0.70f
        PartMaterial.LIPS -> 0.45f
        PartMaterial.SHIRT, PartMaterial.TIE, PartMaterial.PHOTO -> 0.80f
    }
}
