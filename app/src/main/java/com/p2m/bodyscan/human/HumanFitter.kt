package com.p2m.bodyscan.human

import com.p2m.bodyscan.measure.BodyMeasurements
import com.p2m.bodyscan.measure.TorsoProfile
import kotlin.math.abs
import kotlin.math.max

/** What the fit achieved, for logging and the result screen. */
data class FitReport(
    val heightCm: Float, val weightKg: Float, val chestCm: Float, val waistCm: Float, val hipCm: Float,
    val targetHeightCm: Float, val targetWeightKg: Float, val targetChestCm: Float, val targetWaistCm: Float, val targetHipCm: Float,
)

/**
 * Fits [HumanParams] to the scan: height (exact), weight (through enclosed volume x body density), shoulder/torso
 * silhouette widths, and the chest / waist / hip circumferences (through the MakeHuman measure targets).
 * Alternates a few passes because the quantities interact. Deterministic and takes well under a second on a phone.
 */
object HumanFitter {
    private const val DENSITY_KG_PER_L = 1.01f   // average living body incl. lungs ~0.98-1.05

    fun fit(
        body: HumanBody,
        m: BodyMeasurements,
        gender: Float,
        muscle: Float? = null,
        torso: TorsoProfile? = null,
    ): Pair<HumanParams, FitReport> {
        val heightM = m.heightCm / 100f
        val hM = heightM
        val bmi = m.weightKg / (hM * hM)
        // Muscle definition peaks around BMI 23-25 and fades for heavier bodies (no sculpted abs under a heavy build).
        val initMuscle = muscle ?: if (bmi > 25f) (0.52f - (bmi - 25f) * 0.022f).coerceIn(0.18f, 0.52f)
        else (0.48f + (bmi - 22f) * 0.015f).coerceIn(0.35f, 0.52f)
        var p = HumanParams(gender = gender, muscle = initMuscle, weight = weightGuess(m), height = 0.5f)
        // Trust circumference measurements only when they are plausible for this height (a bad scan must not distort the body).
        val chestRaw = m.chest.takeIf { it in m.heightCm * 0.40f..m.heightCm * 0.78f }
        val waistRaw = m.waist.takeIf { it in m.heightCm * 0.33f..m.heightCm * 0.78f }
        val hipRaw = m.hip.takeIf { it in m.heightCm * 0.42f..m.heightCm * 0.80f }

        // Loose shirts / suit jackets often make silhouette waist > chest. Keep chest anatomically supported so the
        // ribcage never collapses concave beneath a wider waist/hip silhouette.
        val chestT = when {
            chestRaw != null && waistRaw != null -> max(chestRaw, waistRaw * 0.96f)
            else -> chestRaw
        }
        val maleLean = gender >= 0.5f && bmi < 28f
        // Male waist must not pinch far below the chest unless the scan measured a genuinely tiny waist.
        val waistT = if (maleLean && waistRaw != null && chestT != null && waistRaw >= chestT * 0.70f) {
            waistRaw.coerceAtLeast(chestT * 0.78f)
        } else waistRaw
        // Male hips never exceed chest/waist on lean builds (loose trousers/shirts inflate the silhouette hip).
        val hipT = if (maleLean && hipRaw != null) {
            hipRaw.coerceAtMost(max(chestT ?: hipRaw, waistT ?: hipRaw) * 0.96f)
        } else hipRaw
        val hipHi = if (maleLean) 0.25f else if (bmi > 28f) 1.05f else 0.80f

        // Target shoulder/torso front width from TorsoProfile (when available) prevents slumped narrow shoulders.
        // Scale to deltoid-inclusive breadth at yFrac=0.81 with a moderate upper cap so shoulders look natural across builds.
        val shoulderWidthT = torso?.at(0.95f)?.get(0)?.times(2f)?.takeIf { it in 0.32f..0.58f }
        val waistWidthT = torso?.at(0.38f)?.get(0)?.times(2f)?.takeIf { it in 0.18f..0.55f }
        val chestWidthT = torso?.at(0.72f)?.get(0)?.times(2f)?.takeIf { it in 0.22f..0.55f }
        val rawChestD = torso?.let { (it.at(0.72f)[1] + it.at(0.72f)[2]).takeIf { d -> d in 0.16f..0.42f } }
        val rawWaistD = torso?.let { (it.at(0.38f)[1] + it.at(0.38f)[2]).takeIf { d -> d in 0.15f..0.44f } }
        // Guard against side-view sleeves or loose tucked blouses inflating depth on slim builds (prevents belly bulge).
        val maxRatio = (0.76f + (bmi - 22f) * 0.018f).coerceIn(0.68f, 0.96f)
        val chestDepthT = rawChestD?.let { d -> chestWidthT?.let { w -> d.coerceAtMost(w * maxRatio) } ?: d }
        val waistDepthT = rawWaistD?.let { d -> waistWidthT?.let { w -> d.coerceAtMost(w * maxRatio) } ?: d }

        repeat(3) {
            p = solveHeight(body, p, heightM)
            p = solveWeight(body, p, m.weightKg)
            // Solve shoulder / upper-torso width first so the upper frame matches the person's build.
            if (shoulderWidthT != null) {
                p = solveExtent(body, p, "shoulder", shoulderWidthT * 1.08f, yFrac = 0.81f, idx = 0, lo = -0.15f, hi = 0.45f)
            } else {
                // Ensure male/broad upper frames aren't pinched when chest/weight are substantial.
                val v = ((bmi - 21f) * 0.04f).coerceIn(0f, 0.45f)
                p = p.withMeasure("shoulder", v)
            }
            p = solveMeasure(body, p, "bust", chestT?.div(100f), lo = -0.6f, hi = if (bmi > 30f) 0.78f else 1.0f) { it.chest }
            p = solveMeasure(body, p, "waist", waistT?.div(100f), lo = -0.8f, hi = if (bmi > 28f) 1.25f else 0.90f) { it.waist }
            p = solveMeasure(body, p, "hips", hipT?.div(100f), lo = -0.8f, hi = hipHi) { it.hip }
            if (waistDepthT != null && chestDepthT != null) {
                val depthMax = (0.28f + (bmi - 22f) * 0.04f).coerceIn(0.18f, 0.72f)
                p = solveExtent(body, p, "torsodepth", (chestDepthT + waistDepthT) * 0.5f, yFrac = 0.65f, idx = 1, lo = -0.5f, hi = depthMax)
            }
        }
        // Weight is typed in by the user (exact) while girths are estimated from a silhouette (noisy): weight wins.
        p = solveWeight(body, p, m.weightKg)
        p = solveHeight(body, p, heightM)
        p = solveWeight(body, p, m.weightKg)
        val kgAfterWeight = body.volumeLitres(body.evaluate(p)) * DENSITY_KG_PER_L
        if (kgAfterWeight < m.weightKg * 0.97f && p.weight >= HumanBody.WEIGHT_MAX * 0.97f) {
            // Very heavy body needs bulk beyond maxweight: scale bulk directly while preserving waist/hip shape.
            p = solveBulk(body, p.copy(weight = HumanBody.WEIGHT_MAX), m.weightKg)
            p = solveHeight(body, p, heightM)
        } else {
            // If girth sliders fight the weight, relax them until weight is honoured.
            repeat(5) {
                val kg = body.volumeLitres(body.evaluate(p)) * DENSITY_KG_PER_L
                if (abs(kg - m.weightKg) <= m.weightKg * 0.03f) return@repeat
                // Heavy bodies: add bulk first so belly/waist/hip proportions survive; relax girths only gently.
                if (kg < m.weightKg && p.weight >= HumanBody.WEIGHT_MAX * 0.9f) {
                    p = solveBulk(body, p.copy(weight = HumanBody.WEIGHT_MAX), m.weightKg)
                    p = solveHeight(body, p, heightM)
                    if (abs(body.volumeLitres(body.evaluate(p)) * DENSITY_KG_PER_L - m.weightKg) <= m.weightKg * 0.03f) return@repeat
                }
                p = p.copy(measures = p.measures.mapValues { it.value * 0.8f })
                p = solveWeight(body, p, m.weightKg)
                p = solveHeight(body, p, heightM)
            }
            if (body.volumeLitres(body.evaluate(p)) * DENSITY_KG_PER_L < m.weightKg * 0.97f) {
                p = solveBulk(body, p.copy(weight = HumanBody.WEIGHT_MAX), m.weightKg)
                p = solveHeight(body, p, heightM)
            }
        }
        val pos = body.evaluate(p)
        val g = body.torsoGirths(pos)
        val report = FitReport(
            body.heightM(pos) * 100f, body.volumeLitres(pos) * DENSITY_KG_PER_L, g.chest * 100f, g.waist * 100f, g.hip * 100f,
            m.heightCm, m.weightKg, m.chest, m.waist, m.hip,
        )
        return p to report
    }

    /** BMI -> weight param starting point (0.5 = BMI ~22). */
    private fun weightGuess(m: BodyMeasurements): Float {
        val h = m.heightCm / 100f
        val bmi = m.weightKg / (h * h)
        return (0.5f + (bmi - 22f) / 20f).coerceIn(0.05f, HumanBody.WEIGHT_MAX)
    }

    private fun solveHeight(body: HumanBody, start: HumanParams, targetM: Float): HumanParams {
        val p = start
        var lo = 0f; var hi = 1f
        repeat(14) {   // bisection: height is monotonic in the height parameter
            val mid = (lo + hi) / 2f
            val h = body.heightM(body.evaluate(p.copy(height = mid)))
            if (h < targetM) lo = mid else hi = mid
        }
        return p.copy(height = (lo + hi) / 2f)
    }

    private fun solveWeight(body: HumanBody, start: HumanParams, targetKg: Float): HumanParams {
        var lo = 0f; var hi = HumanBody.WEIGHT_MAX
        repeat(13) {   // volume is monotonic in the weight parameter
            val mid = (lo + hi) / 2f
            val kg = body.volumeLitres(body.evaluate(start.copy(weight = mid))) * DENSITY_KG_PER_L
            if (kg < targetKg) lo = mid else hi = mid
        }
        return start.copy(weight = (lo + hi) / 2f)
    }

    private fun solveBulk(body: HumanBody, start: HumanParams, targetKg: Float): HumanParams {
        var lo = 0f; var hi = HumanBody.BULK_MAX
        repeat(12) {
            val mid = (lo + hi) / 2f
            val kg = body.volumeLitres(body.evaluate(start.copy(bulk = mid))) * DENSITY_KG_PER_L
            if (kg < targetKg) lo = mid else hi = mid
        }
        return start.copy(bulk = (lo + hi) / 2f)
    }

    private fun solveExtent(
        body: HumanBody, start: HumanParams, key: String, targetM: Float, yFrac: Float, idx: Int, lo: Float, hi: Float,
    ): HumanParams {
        var a = lo; var b = hi
        repeat(8) {
            val mid = (a + b) / 2f
            val pos = body.evaluate(start.withMeasure(key, mid))
            val h = body.heightM(pos)
            val ext = body.torsoExtent(pos, yFrac * h)[idx]
            if (ext < targetM) a = mid else b = mid
        }
        return start.withMeasure(key, (a + b) / 2f)
    }

    private fun solveMeasure(
        body: HumanBody, start: HumanParams, key: String, targetM: Float?, lo: Float = -1f, hi: Float = 1f, read: (TorsoGirths) -> Float,
    ): HumanParams {
        if (targetM == null) return start
        var a = lo; var b = hi
        repeat(9) {   // girth is monotonic in its slider
            val mid = (a + b) / 2f
            val g = read(body.torsoGirths(body.evaluate(start.withMeasure(key, mid))))
            if (g < targetM) a = mid else b = mid
        }
        val v = (a + b) / 2f
        val got = read(body.torsoGirths(body.evaluate(start.withMeasure(key, v))))
        return if (abs(got - targetM) < 0.12f) start.withMeasure(key, v) else start.withMeasure(key, v.coerceIn(lo * 0.9f, hi * 0.9f))
    }
}
