package com.p2m.bodyscan.debug

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanCapture
import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.measure.MeasurementEngine
import com.p2m.bodyscan.vision.CategoryBuilder
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.Landmark
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.PoseFrame
import com.p2m.bodyscan.vision.WorldLandmark
import java.io.ByteArrayInputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Result of running the full vision + measurement pipeline on one still photo (debug builds only). */
class ImageScanResult(
    val bitmap: Bitmap,
    val frame: VisionFrame?,
    val outcome: ScanOutcome?,
    val error: String?,
)

/**
 * Debug helper: feeds a still photo (from assets/testdata) through the same pose -> mask -> category -> measurement
 * code that the live scan uses, so the pipeline can be checked without a person in front of the camera.
 * The photo stands in for the FRONT, FRONT_FINISH and BACK steps (side depth falls back to the width ratio).
 */
class ImageScanRunner(private val context: Context, private val measure: MeasurementEngine) {

    fun listImages(): List<String> =
        context.assets.list(DIR).orEmpty()
            .filter { it.endsWith(".jpg", true) || it.endsWith(".jpeg", true) || it.endsWith(".png", true) }
            .sorted()

    private class Detected(val bmp: Bitmap, val frame: VisionFrame?, val error: String?)

    /** Runs pose + mask + categories on one asset photo. */
    private fun detect(landmarker: PoseLandmarker, name: String): Detected {
        val bmp = decode(name)
        val res = landmarker.detect(BitmapImageBuilder(bmp).build())
        val lms = res?.landmarks()?.firstOrNull()
        val wls = res?.worldLandmarks()?.firstOrNull()
        if (lms == null || wls == null || lms.size != Lm.COUNT) return Detected(bmp, null, "No person detected in $name")
        val w = bmp.width
        val h = bmp.height
        val pose = PoseFrame(
            0L,
            lms.map { Landmark(it.x(), it.y(), it.z(), it.visibility().orElse(0f)) },
            wls.map { WorldLandmark(it.x(), it.y(), it.z(), it.visibility().orElse(0f)) },
            w, h,
        )
        val m = res.segmentationMasks().orElse(null)?.firstOrNull() ?: return Detected(bmp, null, "No segmentation mask")
        val probs = FloatArray(m.width * m.height)
        ByteBufferExtractor.extract(m).duplicate().order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().get(probs)
        val person = CategoryBuilder.threshold(probs)
        if (com.p2m.bodyscan.BuildConfig.DEBUG) android.util.Log.i("DBGMASK", "$name gpu=${gpuDebug()} maskArea=${person.count { it.toInt() != 0 } * 100f / person.size}% maxProb=${probs.max()}")
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val category = CategoryBuilder.build(person, m.width, m.height, pose)
        return Detected(bmp, VisionFrame(pose, PersonMask(m.width, m.height, person), CategoryFrame(m.width, m.height, category, px)), null)
    }

    /** Photo sets: "suit_*" supplies real front / left-profile / back views; any other photo stands in for every step. */
    fun run(name: String, heightCm: Float, weightKg: Float, gender: Float = 1f): ImageScanResult {
        var landmarker: PoseLandmarker? = null
        try {
            landmarker = createLandmarker()
            // The suit photos and the portrait form one sample person: any of them runs the whole set (front, side, back, face).
            // "pN_*" photo sets (real people: pN_front / pN_left / pN_back / pN_face) run as a whole scan
            val person = personPrefix(name)
            val isSet = person != null || name.startsWith("suit_") || name.startsWith("portrait")
            val frontPhoto = if (person != null) "${person}front.jpg" else "suit_front.jpg"
            val frontName = if (person != null) frontPhoto else if (isSet && !name.startsWith("suit_front")) frontPhoto else name
            val main = detect(landmarker, frontName)
            val front = main.frame ?: return ImageScanResult(main.bmp, null, null, main.error)
            val side = if (isSet) detect(landmarker, if (person != null) "${person}left.jpg" else "suit_left.jpg").frame else null
            val back = if (isSet) detect(landmarker, if (person != null) "${person}back.jpg" else "suit_back.jpg").frame else null
            fun five(f: VisionFrame) = List(5) { CapturedFrame(f, 1f) }
            val steps = mutableMapOf(
                ScanStepType.FRONT to five(front),
                ScanStepType.FRONT_FINISH to five(front),
                ScanStepType.BACK to five(back ?: front),
            )
            if (side != null) steps[ScanStepType.SIDE] = five(side)
            val face = buildFace(if (person != null) "${person}face.jpg" else if (isSet) "portrait_closeup.png" else name)
            val r = measure.compute(ScanCapture(heightCm, weightKg, steps))
            val note = if (isSet && (side == null || back == null)) "side/back view not detected; " else ""
            return ImageScanResult(main.bmp, front, r.getOrNull()?.let { m -> ScanOutcome(m, face, com.p2m.bodyscan.avatar.BodyTextureFactory.build(steps, heightCm, face?.let { com.p2m.bodyscan.avatar.FaceSkin.estimate(it) } ?: m.colors.skin, face, m.colors), gender) }, r.exceptionOrNull()?.message ?: note.ifEmpty { null })
        } catch (e: Throwable) {
            return ImageScanResult(runCatching { decode(name) }.getOrNull() ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), null, null, e.toString())
        } finally {
            runCatching { landmarker?.close() }
        }
    }

    /** Builds the face texture/mesh from a (high-resolution) photo, like the live face step does from a still. */
    private fun buildFace(name: String): com.p2m.bodyscan.avatar.FaceAsset? =
        runCatching {
            com.p2m.bodyscan.face.FacePipeline(context, com.p2m.bodyscan.core.ScanConfig().face).use { p ->
                (p.process(decode(name, 1600), applyGate = false) as? com.p2m.bodyscan.face.FaceResult.Success)?.asset
            }
        }.getOrNull()

    private fun createLandmarker(): PoseLandmarker {
        val base = BaseOptions.builder().setModelAssetPath("models/pose_landmarker_full.task").setDelegate(if (gpuDebug()) Delegate.GPU else Delegate.CPU).build()
        val opts = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.IMAGE)
            .setNumPoses(1)
            .setOutputSegmentationMasks(true)
            .build()
        return PoseLandmarker.createFromOptions(context, opts)
    }

    /** Decodes, applies EXIF rotation and downsizes to the live analysis size (long side 640). */
    private fun decode(name: String, longSide: Int = LONG_SIDE): Bitmap {
        val bytes = context.assets.open("$DIR/$name").use { it.readBytes() }
        var bmp = BitmapFactory.decodeStream(ByteArrayInputStream(bytes))
        val rot = when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
        )) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rot != 0f) {
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
            if (rotated !== bmp) bmp.recycle()
            bmp = rotated
        }
        val s = longSide.toFloat() / max(bmp.width, bmp.height)
        if (s < 1f) {
            val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt(), (bmp.height * s).roundToInt(), true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }
        return if (longSide > LONG_SIDE) bmp.copy(Bitmap.Config.ARGB_8888, false) else padded(bmp.copy(Bitmap.Config.ARGB_8888, false))
    }

    /** Adds a >=10% border (edge colour) padded to a 16 px boundary so crop never trips frame gates or MediaPipe stride alignment. */
    private fun padded(src: Bitmap): Bitmap {
        val pad = (max(src.width, src.height) * 0.10f).roundToInt()
        val pw = ((src.width + 2 * pad + 15) / 16) * 16
        val ph = ((src.height + 2 * pad + 15) / 16) * 16
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(src.getPixel(2, src.height / 2))
        c.drawBitmap(src, (pw - src.width) / 2f, (ph - src.height) / 2f, null)
        return out
    }

    companion object {
        private const val DIR = "testdata"

        /** "p3_" for "p3_back.jpg" or "gem1_blonde_" for "gem1_blonde_front.jpg", null for single photos. */
        private const val LONG_SIDE = 640
        private val PERSON = Regex("^(p[0-9]+_|gem[0-9]+_[a-z]+_)")

        fun personPrefix(name: String): String? = PERSON.find(name)?.groupValues?.get(1)
    }
}

/** Debug only: `adb shell setprop debug.bodyscan.gpu 1` runs the photo test with the GPU delegate (to compare masks). */
private fun gpuDebug(): Boolean = try {
    Runtime.getRuntime().exec(arrayOf("getprop", "debug.bodyscan.gpu")).inputStream.bufferedReader().readText().trim() == "1"
} catch (_: Throwable) { false }
