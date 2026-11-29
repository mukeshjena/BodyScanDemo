package com.p2m.bodyscan.measure

import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Pure sRGB (D65) <-> CIE Lab conversions on packed ARGB ints. */
internal object ColorMath {
    private val linear = DoubleArray(256) { i ->
        val c = i / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    private const val XN = 0.95047
    private const val YN = 1.0
    private const val ZN = 1.08883
    private const val EPS = 216.0 / 24389.0
    private const val KAPPA = 24389.0 / 27.0

    private fun f(t: Double) = if (t > EPS) cbrt(t) else (KAPPA * t + 16.0) / 116.0
    private fun finv(t: Double): Double {
        val t3 = t * t * t
        return if (t3 > EPS) t3 else (116.0 * t - 16.0) / KAPPA
    }
    private fun encode(c: Double): Double {
        val v = c.coerceIn(0.0, 1.0)
        return if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055
    }

    /** Writes L,a,b of [argb] (alpha ignored) into out[0..2]. */
    fun argbToLab(argb: Int, out: DoubleArray) {
        val r = linear[(argb shr 16) and 0xFF]
        val g = linear[(argb shr 8) and 0xFF]
        val b = linear[argb and 0xFF]
        val x = 0.4124564 * r + 0.3575761 * g + 0.1804375 * b
        val y = 0.2126729 * r + 0.7151522 * g + 0.0721750 * b
        val z = 0.0193339 * r + 0.1191920 * g + 0.9503041 * b
        val fx = f(x / XN)
        val fy = f(y / YN)
        val fz = f(z / ZN)
        out[0] = 116.0 * fy - 16.0
        out[1] = 500.0 * (fx - fy)
        out[2] = 200.0 * (fy - fz)
    }

    fun argbToLab(argb: Int): DoubleArray = DoubleArray(3).also { argbToLab(argb, it) }

    /** Opaque ARGB int for Lab, clipped to the sRGB gamut. */
    fun labToArgb(l: Double, a: Double, b: Double): Int {
        val fy = (l + 16.0) / 116.0
        val fx = fy + a / 500.0
        val fz = fy - b / 200.0
        val x = finv(fx) * XN
        val y = finv(fy) * YN
        val z = finv(fz) * ZN
        val r = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val g = -0.9692660 * x + 1.8760108 * y + 0.0415560 * z
        val bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        val ri = (encode(r) * 255.0).roundToInt()
        val gi = (encode(g) * 255.0).roundToInt()
        val bi = (encode(bl) * 255.0).roundToInt()
        return (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    fun deltaE(a: DoubleArray, b: DoubleArray): Double {
        val dl = a[0] - b[0]
        val da = a[1] - b[1]
        val db = a[2] - b[2]
        return sqrt(dl * dl + da * da + db * db)
    }

    /** CIE76 colour difference between two ARGB colours. */
    fun deltaE(argb1: Int, argb2: Int): Double = deltaE(argbToLab(argb1), argbToLab(argb2))
}
