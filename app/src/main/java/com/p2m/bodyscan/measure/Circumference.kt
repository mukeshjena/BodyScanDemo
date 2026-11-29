package com.p2m.bodyscan.measure

import kotlin.math.PI
import kotlin.math.sqrt

/** Girth maths. Pure Kotlin. */
object Circumference {
    /**
     * Ramanujan ellipse approximation C ~ pi*[3(a+b) - sqrt((3a+b)(a+3b))] with a = width/2, b = depth/2.
     * Inputs are FULL width and depth (any unit); the result is in the same unit.
     */
    fun ellipse(width: Float, depth: Float): Float {
        if (width <= 0f || depth <= 0f) return 0f
        val a = width / 2.0
        val b = depth / 2.0
        return (PI * (3 * (a + b) - sqrt((3 * a + b) * (a + 3 * b)))).toFloat()
    }

    /** Reference BMI at which girths are left unchanged. */
    const val REFERENCE_BMI = 22f

    /**
     * Gentle girth factor from BMI: +0.25 % per BMI point above 22 (negative below), clamped to 0.97..1.03.
     * Compensates for soft tissue that the silhouette under-/over-states for heavier/lighter builds.
     */
    fun bodyMassFactor(heightCm: Float, weightKg: Float): Float {
        val h = heightCm / 100f
        if (h <= 0f || weightKg <= 0f) return 1f
        val bmi = weightKg / (h * h)
        return (1f + 0.0025f * (bmi - REFERENCE_BMI)).coerceIn(0.97f, 1.03f)
    }
}
