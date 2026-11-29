package com.p2m.bodyscan.face

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.p2m.bodyscan.avatar.FaceAsset
import com.p2m.bodyscan.core.FaceConfig
import kotlin.math.max
import kotlin.math.min

sealed interface FaceResult {
    class Success(val asset: FaceAsset) : FaceResult
    /** [gate] is set when the quality gate rejected the still; [error] when something technical failed. */
    class Failure(val gate: FaceGateResult? = null, val error: String? = null) : FaceResult
}

/**
 * Still photo -> [FaceAsset]. Owns a MediaPipe FaceLandmarker (IMAGE mode, blendshapes on) created lazily and
 * released by [close]. Blocking: call from a background dispatcher. The still is only read, never stored; the caller
 * owns (and should recycle) it. Internal face crops are recycled here. For `STILL_AT_FRONT_STEP`, the scan just
 * calls [process] with the still it took at step 1.
 */
class FacePipeline(context: Context, private val config: FaceConfig) : AutoCloseable {
    private val appContext = context.applicationContext
    private val gate = FaceQualityGate(config)
    private var landmarker: FaceLandmarker? = null
    private val canonical: CanonicalFace by lazy {
        appContext.assets.open(CANONICAL_ASSET).use { CanonicalFace.parse(it) }
    }

    private fun landmarker(): FaceLandmarker = landmarker ?: run {
        val base = BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build()
        val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.IMAGE)
            .setNumFaces(2) // 2 so a second face is detected and rejected
            .setOutputFaceBlendshapes(true)
            .setMinFaceDetectionConfidence(0.5f)
            .setMinFacePresenceConfidence(0.5f)
            .build()
        FaceLandmarker.createFromOptions(appContext, opts).also { landmarker = it }
    }

    /** Run the detector on [still]. */
    @Synchronized
    fun analyze(still: Bitmap): FaceAnalysis {
        val src = if (still.config == Bitmap.Config.ARGB_8888) still else still.copy(Bitmap.Config.ARGB_8888, false)
        try {
            val result = landmarker().detect(BitmapImageBuilder(src).build())
            val faces = result.faceLandmarks()
            if (faces.isNotEmpty()) {
                val first = faces[0]
                val xyz = FloatArray(first.size * 3)
                first.forEachIndexed { i, l -> xyz[3 * i] = l.x(); xyz[3 * i + 1] = l.y(); xyz[3 * i + 2] = l.z() }
                val shapes = HashMap<String, Float>()
                val bs = result.faceBlendshapes()
                if (bs.isPresent && bs.get().isNotEmpty()) {
                    bs.get()[0].forEach { shapes[it.categoryName()] = it.score() }
                }
                return FaceAnalysis(faces.size, FaceLandmarks(xyz), shapes, still.width, still.height)
            }
            // Fallback for distant full-body stills (e.g. debug photo tests): zoom into upper head band and remap.
            if (still.height > still.width) {
                val cx0 = (still.width * 0.15f).toInt()
                val cw = max(1, (still.width * 0.70f).toInt())
                val ch = max(1, (still.height * 0.36f).toInt())
                val crop = Bitmap.createBitmap(src, cx0, 0, cw, ch)
                val up = Bitmap.createScaledBitmap(crop, cw * 2, ch * 2, true)
                try {
                    val res2 = landmarker().detect(BitmapImageBuilder(up).build())
                    val f2 = res2.faceLandmarks()
                    if (f2.isNotEmpty()) {
                        val first = f2[0]
                        val xyz = FloatArray(first.size * 3)
                        first.forEachIndexed { i, l ->
                            xyz[3 * i] = (cx0 + l.x() * cw) / still.width
                            xyz[3 * i + 1] = (l.y() * ch) / still.height
                            xyz[3 * i + 2] = l.z() * cw / still.width
                        }
                        val shapes = HashMap<String, Float>()
                        val bs = res2.faceBlendshapes()
                        if (bs.isPresent && bs.get().isNotEmpty()) {
                            bs.get()[0].forEach { shapes[it.categoryName()] = it.score() }
                        }
                        return FaceAnalysis(f2.size, FaceLandmarks(xyz), shapes, still.width, still.height)
                    }
                } finally {
                    up.recycle()
                    crop.recycle()
                }
            }
            return FaceAnalysis(0, null, emptyMap(), still.width, still.height)
        } finally {
            if (src !== still) src.recycle()
        }
    }

    /** Full gate (geometry + blendshapes + image statistics) on an analysed still. */
    fun evaluate(still: Bitmap, analysis: FaceAnalysis): FaceGateResult =
        gate.evaluate(analysis) {
            val lm = analysis.landmarks!!
            withFaceCrop(still, lm) { argb, w, h, cropLm -> FaceQualityGate.computeStats(argb, w, h, cropLm) }
        }

    /** Build the asset from an analysed still (no gating). */
    fun build(still: Bitmap, analysis: FaceAnalysis): FaceResult {
        val lm = analysis.landmarks ?: return FaceResult.Failure(FaceGateResult(false, listOf(FaceGateReason.NO_FACE)))
        return try {
            // The crop may be rescaled, so measure the face in the ORIGINAL still.
            val srcFaceW = FaceMath.faceWidthPx(lm, still.width, still.height)
            val asset = withFaceCrop(still, lm) { argb, w, h, cropLm ->
                FaceAssetFactory.fromPixels(argb, w, h, cropLm, canonical, config.textureSize, sourceFaceWidthPx = srcFaceW)
            }
            FaceResult.Success(asset)
        } catch (t: Throwable) {
            FaceResult.Failure(error = t.message ?: t.javaClass.simpleName)
        }
    }

    /** analyze + (optionally) gate + build in one call. */
    fun process(still: Bitmap, applyGate: Boolean = true): FaceResult {
        val analysis = try { analyze(still) } catch (t: Throwable) {
            return FaceResult.Failure(error = t.message ?: t.javaClass.simpleName)
        }
        if (applyGate) {
            val g = evaluate(still, analysis)
            if (!g.passed) return FaceResult.Failure(gate = g)
        } else if (analysis.landmarks == null) {
            return FaceResult.Failure(FaceGateResult(false, listOf(FaceGateReason.NO_FACE)))
        }
        return build(still, analysis)
    }

    @Synchronized
    override fun close() {
        landmarker?.close()
        landmarker = null
    }

    /** Crops the face (+margin, capped to [MAX_CROP] px wide), reads its pixels, runs [block], recycles the crop. */
    private fun <T> withFaceCrop(
        still: Bitmap, lm: FaceLandmarks, block: (IntArray, Int, Int, FaceLandmarks) -> T,
    ): T {
        val iw = still.width; val ih = still.height
        val b = FaceMath.boundsPx(lm, iw, ih)
        val mx = (b[2] - b[0]) * 0.25f; val my = (b[3] - b[1]) * 0.25f
        val x0 = max(0f, b[0] - mx).toInt(); val y0 = max(0f, b[1] - my).toInt()
        val x1 = min(iw.toFloat(), b[2] + mx).toInt(); val y1 = min(ih.toFloat(), b[3] + my).toInt()
        val cw = max(1, x1 - x0); val ch = max(1, y1 - y0)
        val cropLm = lm.rebased(iw, ih, x0.toFloat(), y0.toFloat(), cw.toFloat(), ch.toFloat())
        var crop = Bitmap.createBitmap(still, x0, y0, cw, ch)
        if (crop.width > MAX_CROP) {
            val scaled = Bitmap.createScaledBitmap(crop, MAX_CROP, max(1, crop.height * MAX_CROP / crop.width), true)
            if (crop !== still) crop.recycle()
            crop = scaled
        }
        try {
            val px = IntArray(crop.width * crop.height)
            crop.getPixels(px, 0, crop.width, 0, 0, crop.width, crop.height)
            return block(px, crop.width, crop.height, cropLm)
        } finally {
            if (crop !== still) crop.recycle()
        }
    }

    companion object {
        const val MODEL_ASSET = "models/face_landmarker.task"
        const val CANONICAL_ASSET = "face/canonical_face.bin"
        private const val MAX_CROP = 2048
    }
}
