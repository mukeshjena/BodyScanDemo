package com.p2m.bodyscan.face

import com.p2m.bodyscan.avatar.FaceAsset
import kotlin.math.cbrt
import kotlin.math.pow

/** sRGB <-> CIE Lab (D65), pure. Lab triplets are returned in a caller-provided FloatArray(3). */
object ColorLab {
    private val lin = FloatArray(256) { i ->
        val c = i / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    private fun f(t: Float) = if (t > 0.008856f) cbrt(t) else 7.787f * t + 16f / 116f
    private fun finv(t: Float): Float { val t3 = t * t * t; return if (t3 > 0.008856f) t3 else (t - 16f / 116f) / 7.787f }
    private fun gamma(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.0031308f) 12.92f * v else 1.055f * v.pow(1f / 2.4f) - 0.055f
    }

    fun toLab(argb: Int, out: FloatArray) {
        val r = lin[(argb shr 16) and 0xFF]; val g = lin[(argb shr 8) and 0xFF]; val b = lin[argb and 0xFF]
        val x = (0.4124564f * r + 0.3575761f * g + 0.1804375f * b) / 0.95047f
        val y = 0.2126729f * r + 0.7151522f * g + 0.0721750f * b
        val z = (0.0193339f * r + 0.1191920f * g + 0.9503041f * b) / 1.08883f
        val fx = f(x); val fy = f(y); val fz = f(z)
        out[0] = 116f * fy - 16f; out[1] = 500f * (fx - fy); out[2] = 200f * (fy - fz)
    }

    /** Keeps the given alpha byte of [alpha]. */
    fun toArgb(l: Float, a: Float, b: Float, alpha: Int): Int {
        val fy = (l + 16f) / 116f; val fx = fy + a / 500f; val fz = fy - b / 200f
        val x = finv(fx) * 0.95047f; val y = finv(fy); val z = finv(fz) * 1.08883f
        val r = 3.2404542f * x - 1.5371385f * y - 0.4985314f * z
        val g = -0.9692660f * x + 1.8760108f * y + 0.0415560f * z
        val bl = 0.0556434f * x - 0.2040259f * y + 1.0572252f * z
        fun q(c: Float) = (gamma(c) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (q(r) shl 16) or (q(g) shl 8) or q(bl)
    }
}

/**
 * Shift the face texture colour towards [targetSkinArgb] so there is no visible seam at the neck.
 * The shift is computed in Lab from forehead and cheek patches (found through the asset's own UVs) and applied to
 * every non-transparent pixel: a,b by [strength], L by half of it. Highlights above L=85 are softly compressed.
 * Mutates [FaceAsset.textureArgb] in place. Safe to call on a freshly produced asset only once per target colour.
 */
fun matchToSkin(asset: FaceAsset, targetSkinArgb: Int, strength: Float = 0.85f) {
    val size = asset.textureSize
    val tex = asset.textureArgb
    val lab = FloatArray(3)
    var sl = 0.0; var sa = 0.0; var sb = 0.0; var n = 0
    val r = (size * 0.02f).toInt().coerceAtLeast(2)
    for (idx in FaceIdx.FOREHEAD_SAMPLES + FaceIdx.CHEEK_SAMPLES) {
        if (2 * idx + 1 >= asset.meshUvs.size) continue
        val cx = (asset.meshUvs[2 * idx] * size).toInt()
        val cy = (asset.meshUvs[2 * idx + 1] * size).toInt()
        for (y in (cy - r).coerceAtLeast(0)..(cy + r).coerceAtMost(size - 1)) {
            for (x in (cx - r).coerceAtLeast(0)..(cx + r).coerceAtMost(size - 1)) {
                val p = tex[y * size + x]
                if ((p ushr 24) < 200) continue
                ColorLab.toLab(p, lab)
                sl += lab[0]; sa += lab[1]; sb += lab[2]; n++
            }
        }
    }
    if (n == 0) return
    val target = FloatArray(3)
    ColorLab.toLab(targetSkinArgb or (0xFF shl 24), target)
    val dl = (target[0] - (sl / n).toFloat()) * strength * 0.5f
    val da = (target[1] - (sa / n).toFloat()) * strength
    val db = (target[2] - (sb / n).toFloat()) * strength
    for (i in tex.indices) {
        val p = tex[i]
        val alpha = p ushr 24
        if (alpha == 0) continue
        ColorLab.toLab(p, lab)
        var l = lab[0] + dl
        if (l > 85f) l = 85f + (l - 85f) * 0.5f
        tex[i] = ColorLab.toArgb(l.coerceIn(0f, 100f), lab[1] + da, lab[2] + db, alpha)
    }
}
