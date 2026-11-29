package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PoseFrame
import kotlin.math.abs
import kotlin.math.sqrt

/** Body rows and landmark geometry of one frame, in silhouette pixel coordinates. */
internal class Rows(
    val shoulderY: Float, val hipY: Float, val kneeY: Float, val ankleY: Float,
    val chestY: Float, val waistY: Float, val hipRowY: Float, val thighY: Float, val calfY: Float,
    val shoulderMidX: Float, val hipMidX: Float, val shoulderDistPx: Float, val hipDistPx: Float,
    /** Leg A is the leg whose hip is further left in the image. */
    val hipAX: Float, val hipBX: Float, val kneeAX: Float, val kneeBX: Float, val ankleAX: Float, val ankleBX: Float,
)

/** A frame that passed all gates. */
internal class FrameGeo(
    val sil: Silhouette,
    val pose: PoseFrame,
    val quality: Float,
    val cmPerPx: Float,
    val visibility: Float,
    val rows: Rows,
)

/** Per-level values in cm (NaN = not measurable in this frame). */
internal class LevelValues(
    val chest: Float, val waist: Float, val hip: Float, val thigh: Float, val calf: Float, val clamps: Int,
)

internal class Analysis(val geo: FrameGeo?, val rejection: String?)

internal object FrameAnalyzer {
    /** Nose-to-ankle distance as a fraction of standing height (ankle ~4 % of height, nose ~92.5 %). */
    const val ANKLE_NOSE_RATIO = 0.885f
    const val MIN_AREA_FRACTION = 0.02f
    const val MAX_AREA_FRACTION = 0.65f
    /** Allowed deviation between mask height and landmark-estimated height. */
    const val LANDMARK_HEIGHT_TOLERANCE = 0.15f
    /** Allowed deviation of a frame's cm/px from the median of its group. */
    const val SCALE_TOLERANCE = 0.12f

    const val CHEST_WIDTH_BOUND = 0.90f   // x shoulder-joint distance
    const val WAIST_WIDTH_BOUND = 1.0f    // x shoulder-joint distance
    const val HIP_WIDTH_BOUND = 1.9f      // x hip-joint distance
    const val LEG_WIDTH_BOUND = 1.4f      // x hip-joint distance
    const val HIP_ROW_OFFSET = 0.05f      // of torso length below the hip landmarks
    const val THIGH_ROW_RATIO = 0.40f     // hip -> knee
    const val CALF_ROW_RATIO = 0.30f      // knee -> ankle

    private val requiredPairs = listOf(
        Lm.L_SHOULDER to Lm.R_SHOULDER, Lm.L_HIP to Lm.R_HIP, Lm.L_KNEE to Lm.R_KNEE, Lm.L_ANKLE to Lm.R_ANKLE,
    )

    /** Visibility check; returns mean visibility or null (with [why] set) if a required landmark is too weak. */
    private fun visibility(pose: PoseFrame, minVis: Float, lateral: Boolean): Pair<Float?, String?> {
        var sum = pose.image[Lm.NOSE].visibility
        var n = 1
        if (pose.image[Lm.NOSE].visibility < minVis) return null to "nose not visible"
        for ((l, r) in requiredPairs) {
            val a = pose.image[l].visibility
            val b = pose.image[r].visibility
            val bad = if (lateral) maxOf(a, b) < minVis else minOf(a, b) < minVis
            if (bad) return null to "landmark ${if (a < b) l else r} not visible"
            sum += a + b
            n += 2
        }
        return sum / n to null
    }

    fun analyse(cf: CapturedFrame, heightCm: Float, config: ScanConfig, lateral: Boolean): Analysis {
        val pose = cf.frame.pose
        if (!pose.hasPerson) return Analysis(null, "no person in pose")
        val (vis, why) = visibility(pose, config.minLandmarkVisibility, lateral)
        if (vis == null) return Analysis(null, why)
        val sil = Silhouette.from(cf.frame) ?: return Analysis(null, "no mask")
        val area = sil.area().toFloat() / (sil.width * sil.height)
        if (area < MIN_AREA_FRACTION || area > MAX_AREA_FRACTION) {
            if (com.p2m.bodyscan.BuildConfig.DEBUG) System.err.println("MASKAREA fraction=$area size=${sil.width}x${sil.height} lateral=$lateral")
            return Analysis(null, "mask area not sane")
        }
        val ext = sil.verticalExtent() ?: return Analysis(null, "empty mask")
        if (ext.first <= 1 || ext.last >= sil.height - 2) return Analysis(null, "person cut off by frame edge")
        val pxHeight = (ext.last - ext.first + 1).toFloat()
        if (pxHeight < sil.height * 0.3f) return Analysis(null, "person too small in frame")

        val im = pose.image
        val w = sil.width.toFloat()
        val h = sil.height.toFloat()
        val ankleMidY = (im[Lm.L_ANKLE].y + im[Lm.R_ANKLE].y) / 2f * h
        val estPx = abs(ankleMidY - im[Lm.NOSE].y * h) / ANKLE_NOSE_RATIO
        if (abs(estPx / pxHeight - 1f) > LANDMARK_HEIGHT_TOLERANCE)
            return Analysis(null, "mask height disagrees with landmarks")

        val shY = (im[Lm.L_SHOULDER].y + im[Lm.R_SHOULDER].y) / 2f * h
        val hipY = (im[Lm.L_HIP].y + im[Lm.R_HIP].y) / 2f * h
        val kneeY = (im[Lm.L_KNEE].y + im[Lm.R_KNEE].y) / 2f * h
        val torso = hipY - shY
        if (torso < pxHeight * 0.1f) return Analysis(null, "implausible torso landmarks")
        val aLeft = im[Lm.L_HIP].x <= im[Lm.R_HIP].x
        fun pick(l: Int, r: Int, first: Boolean) = if (aLeft == first) im[l].x * w else im[r].x * w
        val rows = Rows(
            shoulderY = shY, hipY = hipY, kneeY = kneeY, ankleY = ankleMidY,
            chestY = shY + config.chestRowRatio * torso,
            waistY = shY + config.waistRowRatio * torso,
            hipRowY = hipY + HIP_ROW_OFFSET * torso,
            thighY = hipY + THIGH_ROW_RATIO * (kneeY - hipY),
            calfY = kneeY + CALF_ROW_RATIO * (ankleMidY - kneeY),
            shoulderMidX = (im[Lm.L_SHOULDER].x + im[Lm.R_SHOULDER].x) / 2f * w,
            hipMidX = (im[Lm.L_HIP].x + im[Lm.R_HIP].x) / 2f * w,
            shoulderDistPx = abs(im[Lm.L_SHOULDER].x - im[Lm.R_SHOULDER].x) * w,
            hipDistPx = abs(im[Lm.L_HIP].x - im[Lm.R_HIP].x) * w,
            hipAX = pick(Lm.L_HIP, Lm.R_HIP, true), hipBX = pick(Lm.L_HIP, Lm.R_HIP, false),
            kneeAX = pick(Lm.L_KNEE, Lm.R_KNEE, true), kneeBX = pick(Lm.L_KNEE, Lm.R_KNEE, false),
            ankleAX = pick(Lm.L_ANKLE, Lm.R_ANKLE, true), ankleBX = pick(Lm.L_ANKLE, Lm.R_ANKLE, false),
        )
        return Analysis(FrameGeo(sil, pose, cf.quality, heightCm / pxHeight, vis, rows), null)
    }

    /** Widths from a frontal/back frame (arms excluded by torso run + landmark-derived bounds). */
    fun frontalWidths(g: FrameGeo): LevelValues {
        val r = g.rows
        val s = g.sil
        var clamps = 0
        fun cxAt(y: Float) = RowMeasure.lerp(r.shoulderMidX, r.hipMidX, (y - r.shoulderY) / (r.hipY - r.shoulderY))
        fun torso(y: Float, bound: Float): Float {
            val e = RowMeasure.extentAt(s, y, cxAt(y), maxWidthPx = bound * if (bound == HIP_WIDTH_BOUND) r.hipDistPx else r.shoulderDistPx)
            if (e?.clamped == true) clamps++
            return e?.let { it.widthPx * g.cmPerPx } ?: Float.NaN
        }
        fun leg(y: Float, t: Float): Float {
            val mid = (r.hipAX + r.hipBX) / 2f
            val max = LEG_WIDTH_BOUND * r.hipDistPx
            val a = RowMeasure.extentAt(s, y, RowMeasure.lerp(r.hipAX, r.kneeAX, t), maxWidthPx = max, clipRight = mid)
            val b = RowMeasure.extentAt(s, y, RowMeasure.lerp(r.hipBX, r.kneeBX, t), maxWidthPx = max, clipLeft = mid)
            val ws = listOfNotNull(a, b).map { it.widthPx * g.cmPerPx }
            clamps += listOfNotNull(a, b).count { it.clamped }
            return if (ws.isEmpty()) Float.NaN else ws.average().toFloat()
        }
        // calf: interpolate between knee and ankle x
        fun calf(): Float {
            val max = LEG_WIDTH_BOUND * r.hipDistPx
            val mid = (r.hipAX + r.hipBX) / 2f
            val t = CALF_ROW_RATIO
            val a = RowMeasure.extentAt(s, r.calfY, RowMeasure.lerp(r.kneeAX, r.ankleAX, t), maxWidthPx = max, clipRight = mid)
            val b = RowMeasure.extentAt(s, r.calfY, RowMeasure.lerp(r.kneeBX, r.ankleBX, t), maxWidthPx = max, clipLeft = mid)
            val ws = listOfNotNull(a, b).map { it.widthPx * g.cmPerPx }
            return if (ws.isEmpty()) Float.NaN else ws.average().toFloat()
        }
        return LevelValues(
            chest = torso(r.chestY, CHEST_WIDTH_BOUND),
            waist = torso(r.waistY, WAIST_WIDTH_BOUND),
            hip = torso(r.hipRowY, HIP_WIDTH_BOUND),
            thigh = leg(r.thighY, THIGH_ROW_RATIO),
            calf = calf(),
            clamps = clamps,
        )
    }

    /** Depths from a side frame: largest/centre run at the same rows (re-derived from this frame's landmarks). */
    fun lateralDepths(g: FrameGeo): LevelValues {
        val r = g.rows
        val s = g.sil
        val cx = (r.shoulderMidX + r.hipMidX) / 2f
        fun at(y: Float, centre: Float): Float =
            RowMeasure.extentAt(s, y, centre, fallbackLargest = true)?.let { it.widthPx * g.cmPerPx } ?: Float.NaN
        val legCx = (r.hipAX + r.hipBX + r.kneeAX + r.kneeBX) / 4f
        val calfCx = (r.kneeAX + r.kneeBX + r.ankleAX + r.ankleBX) / 4f
        return LevelValues(
            chest = at(r.chestY, cx), waist = at(r.waistY, cx), hip = at(r.hipRowY, cx),
            thigh = at(r.thighY, legCx), calf = at(r.calfY, calfCx), clamps = 0,
        )
    }

    /** World-landmark lengths in cm, reconciled per frame with the typed height. Null if world data is unusable. */
    class WorldLengths(
        val shoulder: Float, val torso: Float, val arm: Float, val upperArm: Float, val forearm: Float,
        val thigh: Float, val shin: Float,
    )

    fun worldLengths(pose: PoseFrame, heightCm: Float): WorldLengths? {
        val w = pose.world
        fun d(i: Int, j: Int): Float {
            val a = w[i]; val b = w[j]
            val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
        fun mid(i: Int, j: Int) = Triple((w[i].x + w[j].x) / 2, (w[i].y + w[j].y) / 2, (w[i].z + w[j].z) / 2)
        fun dm(a: Triple<Float, Float, Float>, b: Triple<Float, Float, Float>): Float {
            val dx = a.first - b.first; val dy = a.second - b.second; val dz = a.third - b.third
            return sqrt(dx * dx + dy * dy + dz * dz)
        }
        val ankles = mid(Lm.L_ANKLE, Lm.R_ANKLE)
        val nose = Triple(w[Lm.NOSE].x, w[Lm.NOSE].y, w[Lm.NOSE].z)
        val estHeightM = dm(nose, ankles) / ANKLE_NOSE_RATIO
        if (estHeightM < 0.4f || estHeightM > 4f) return null
        val k = heightCm / (estHeightM * 100f)   // world metres -> cm, reconciled with the typed height
        val upper = (d(Lm.L_SHOULDER, Lm.L_ELBOW) + d(Lm.R_SHOULDER, Lm.R_ELBOW)) / 2f
        val fore = (d(Lm.L_ELBOW, Lm.L_WRIST) + d(Lm.R_ELBOW, Lm.R_WRIST)) / 2f
        val thigh = (d(Lm.L_HIP, Lm.L_KNEE) + d(Lm.R_HIP, Lm.R_KNEE)) / 2f
        val shin = (d(Lm.L_KNEE, Lm.L_ANKLE) + d(Lm.R_KNEE, Lm.R_ANKLE)) / 2f
        return WorldLengths(
            shoulder = d(Lm.L_SHOULDER, Lm.R_SHOULDER) * 100f * k,
            torso = dm(mid(Lm.L_SHOULDER, Lm.R_SHOULDER), mid(Lm.L_HIP, Lm.R_HIP)) * 100f * k,
            arm = (upper + fore) * 100f * k, upperArm = upper * 100f * k, forearm = fore * 100f * k,
            thigh = thigh * 100f * k, shin = shin * 100f * k,
        )
    }
}
