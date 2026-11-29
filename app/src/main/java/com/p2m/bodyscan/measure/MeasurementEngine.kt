package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.MeasurementResult
import com.p2m.bodyscan.core.ScanCapture
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a [ScanCapture] into approximate body measurements and colours. Pure Kotlin (no android.*).
 *
 * Pipeline: per-frame gates + scale calibration (cm/px = typed height / mask pixel height, cross-checked with
 * landmarks) -> widths from frontal/back frames, depths from side frames -> ellipse girths x BMI mass factor x
 * config correction -> lengths from world landmarks -> colours. Returns Result.failure([MeasurementException])
 * when data is too poor.
 */
class MeasurementEngine @Inject constructor() {

    fun compute(capture: ScanCapture, config: ScanConfig = ScanConfig()): Result<MeasurementResult> = try {
        Result.success(run(capture, config))
    } catch (e: MeasurementException) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(MeasurementException("Unexpected measurement error: ${e.message}", e))
    }

    private class Group(val geos: List<FrameGeo>, val rejections: List<String>, val total: Int)

    private fun analyseGroup(frames: List<CapturedFrame>, capture: ScanCapture, config: ScanConfig, lateral: Boolean): Group {
        val rejections = ArrayList<String>()
        val ok = ArrayList<FrameGeo>()
        for (f in frames) {
            val a = FrameAnalyzer.analyse(f, capture.heightCm, config, lateral)
            if (a.geo != null) ok.add(a.geo) else rejections.add(a.rejection ?: "unknown")
        }
        if (ok.size < 2) return Group(ok, rejections, frames.size)
        val median = Stats.median(ok.map { it.cmPerPx })
        val kept = ok.filter {
            val good = abs(it.cmPerPx / median - 1f) <= FrameAnalyzer.SCALE_TOLERANCE
            if (!good) rejections.add("inconsistent scale")
            good
        }
        return Group(kept, rejections, frames.size)
    }

    private fun run(capture: ScanCapture, config: ScanConfig): MeasurementResult {
        val height = capture.heightCm
        val weight = capture.weightKg
        if (!(height in MIN_HEIGHT..MAX_HEIGHT)) throw MeasurementException("Height $height cm is outside $MIN_HEIGHT..$MAX_HEIGHT cm")
        if (!(weight in MIN_WEIGHT..MAX_WEIGHT)) throw MeasurementException("Weight $weight kg is outside $MIN_WEIGHT..$MAX_WEIGHT kg")

        val frontalFrames = FRONTAL_STEPS.flatMap { capture.frames[it].orEmpty() }
        val sideFrames = capture.frames[ScanStepType.SIDE].orEmpty()
        val frontal = analyseGroup(frontalFrames, capture, config, lateral = false)
        if (frontal.geos.size < MIN_FRONTAL_FRAMES) {
            throw MeasurementException(
                "Only ${frontal.geos.size} of ${frontal.total} front/back frames were usable (need $MIN_FRONTAL_FRAMES)" +
                    summarise(frontal.rejections)
            )
        }
        val side = analyseGroup(sideFrames, capture, config, lateral = true)
        val sideUsable = side.geos.size >= MIN_SIDE_FRAMES

        val bestFront = frontal.geos.sortedByDescending { it.quality }.take(MAX_FRAMES_USED)
        val bestSide = side.geos.sortedByDescending { it.quality }.take(MAX_FRAMES_USED)
        val widths = bestFront.map { FrameAnalyzer.frontalWidths(it) }
        val depths = if (sideUsable) bestSide.map { FrameAnalyzer.lateralDepths(it) } else emptyList()

        fun med(list: List<LevelValues>, f: (LevelValues) -> Float, minCount: Int = 2): Float {
            val v = list.map(f).filter { !it.isNaN() }
            return if (v.size >= minCount) Stats.median(v) else Float.NaN
        }
        val chestW = med(widths, { it.chest })
        val waistW = med(widths, { it.waist })
        val hipW = med(widths, { it.hip })
        if (chestW.isNaN() || waistW.isNaN() || hipW.isNaN())
            throw MeasurementException("Could not measure the torso silhouette (chest/waist/hip rows missing)")
        var estimated = 0
        val thighW = med(widths, { it.thigh }).let { if (it.isNaN()) { estimated++; hipW * 0.5f } else it }

        fun depthFor(w: Float, measured: Float, ratio: Float): Float {
            if (measured.isNaN() || !sideUsable) return w * ratio
            val lo = w * DEPTH_RATIO_MIN
            val hi = w * DEPTH_RATIO_MAX
            if (measured < lo || measured > hi) estimated++
            return measured.coerceIn(lo, hi)
        }
        val chestD = depthFor(chestW, med(depths, { it.chest }), RATIO_CHEST)
        val waistD = depthFor(waistW, med(depths, { it.waist }), RATIO_WAIST)
        val hipD = depthFor(hipW, med(depths, { it.hip }), RATIO_HIP)
        val thighD = depthFor(thighW, med(depths, { it.thigh }), RATIO_THIGH)

        val mass = Circumference.bodyMassFactor(height, weight)
        val corr = config.measurementCorrection
        fun girth(w: Float, d: Float, k: Float) = Circumference.ellipse(w, d) * mass * k

        // Lengths from world landmarks (frontal/back frames only), median over best frames.
        val worlds = bestFront.mapNotNull { FrameAnalyzer.worldLengths(it.pose, height) }
        fun wmed(f: (FrameAnalyzer.WorldLengths) -> Float) = Stats.median(worlds.map(f))
        val shoulderRaw = if (worlds.isNotEmpty()) wmed { it.shoulder }
        else Stats.median(bestFront.map { it.rows.shoulderDistPx * it.cmPerPx })
        val torsoLen = if (worlds.isNotEmpty()) wmed { it.torso } else height * 0.30f
        val armLen = if (worlds.isNotEmpty()) wmed { it.arm } else height * 0.33f
        val inseam = if (worlds.isNotEmpty()) wmed { it.thigh } + wmed { it.shin } else height * 0.45f

        val chest = girth(chestW, chestD, corr.chest).coerceIn(55f, 170f)
        val waist = girth(waistW, waistD, corr.waist).coerceIn(45f, 170f)
        val hip = girth(hipW, hipD, corr.hip).coerceIn(60f, 180f)
        val thigh = girth(thighW, thighD, corr.thigh).coerceIn(30f, 110f)

        val bm = BodyMeasurements(
            heightCm = height, weightKg = weight,
            shoulderWidth = (shoulderRaw * corr.shoulder).coerceIn(25f, 65f),
            chest = chest, waist = waist, hip = hip, thigh = thigh,
            inseam = inseam.coerceIn(height * 0.30f, height * 0.60f),
            torsoLength = torsoLen.coerceIn(height * 0.20f, height * 0.40f),
            armLength = armLen.coerceIn(height * 0.25f, height * 0.45f),
            confidence = confidence(bestFront, widths, sideUsable, bestSide.size, estimated, worlds.isNotEmpty()),
        )
        if (bm.confidence < MIN_CONFIDENCE)
            throw MeasurementException("Measurement confidence too low (%.2f)".format(bm.confidence) + summarise(frontal.rejections))

        val profile = try { TorsoProfiler.extract(bestFront, bestSide.takeIf { sideUsable }.orEmpty()) } catch (_: Exception) { null }
        val headProfile = try { HeadProfiler.extract(bestFront, bestSide.takeIf { sideUsable }.orEmpty()) } catch (_: Exception) { null }
        return MeasurementResult(bm, ColorSampler.sample(capture.frames), profile, headProfile)
    }

    private fun confidence(
        front: List<FrameGeo>, widths: List<LevelValues>, sideUsable: Boolean, sideCount: Int,
        estimated: Int, haveWorld: Boolean,
    ): Float {
        val vis = front.map { it.visibility }.average().toFloat()
        val frameScore = min(1f, front.size / 6f)
        val scaleCv = Stats.cv(front.map { it.cmPerPx })
        val widthCv = listOf({ v: LevelValues -> v.chest }, { v: LevelValues -> v.waist }, { v: LevelValues -> v.hip })
            .map { f -> Stats.cv(widths.map(f).filter { !it.isNaN() }) }.average().toFloat()
        val consistency = (1f - min(1f, scaleCv * 8f)) * 0.5f + (1f - min(1f, widthCv * 4f)) * 0.5f
        var c = 0.35f * vis + 0.30f * frameScore + 0.35f * consistency
        c *= when {
            !sideUsable -> 0.75f
            sideCount < 3 -> 0.92f
            else -> 1f
        }
        c *= max(0.5f, 1f - 0.07f * estimated)
        if (!haveWorld) c *= 0.9f
        return c.coerceIn(0f, 1f)
    }

    private fun summarise(rejections: List<String>): String =
        if (rejections.isEmpty()) "" else
            " [" + rejections.groupingBy { it }.eachCount().entries.joinToString("; ") { "${it.key} x${it.value}" } + "]"

    companion object {
        const val MIN_HEIGHT = 100f
        const val MAX_HEIGHT = 230f
        const val MIN_WEIGHT = 25f
        const val MAX_WEIGHT = 250f
        const val MIN_FRONTAL_FRAMES = 3
        const val MIN_SIDE_FRAMES = 2
        const val MAX_FRAMES_USED = 12
        const val MIN_CONFIDENCE = 0.30f
        /** Depth/width ratios used when no side view is available (population averages). */
        const val RATIO_CHEST = 0.70f
        const val RATIO_WAIST = 0.75f
        const val RATIO_HIP = 0.72f
        const val RATIO_THIGH = 0.95f
        const val DEPTH_RATIO_MIN = 0.45f
        const val DEPTH_RATIO_MAX = 1.05f
        private val FRONTAL_STEPS = listOf(ScanStepType.FRONT, ScanStepType.FRONT_FINISH, ScanStepType.BACK)
    }
}
