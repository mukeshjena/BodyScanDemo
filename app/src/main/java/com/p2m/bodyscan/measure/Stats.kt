package com.p2m.bodyscan.measure

import kotlin.math.abs
import kotlin.math.sqrt

/** Small pure statistics helpers. */
internal object Stats {
    /** Median; NaN for an empty list. Even counts average the two middle values. */
    fun median(values: List<Float>): Float {
        if (values.isEmpty()) return Float.NaN
        val s = values.sorted()
        val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2f
    }

    /** Coefficient of variation (std / |mean|); 0 for fewer than 2 values. */
    fun cv(values: List<Float>): Float {
        if (values.size < 2) return 0f
        val mean = values.sum() / values.size
        if (mean == 0f) return 0f
        var acc = 0.0
        for (v in values) acc += (v - mean).toDouble() * (v - mean)
        return (sqrt(acc / values.size) / abs(mean)).toFloat()
    }
}
