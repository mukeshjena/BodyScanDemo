package com.p2m.bodyscan.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarkerResult
import com.p2m.bodyscan.camera.CameraSettings
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.VisionFrame
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * MediaPipe pose (LIVE_STREAM) + multiclass segmentation, fed by CameraX [ImageAnalysis].
 *
 * Every frame is rotated upright (ImageProxy.rotationDegrees) and downscaled to about
 * [ScanConfig.analysisWidth] x [ScanConfig.analysisHeight] BEFORE detection. MediaPipe sees the un-mirrored upright image
 * (so left/right labels and world landmarks are anatomically correct); image-space outputs (landmarks, masks, colour
 * frame) are then mirrored horizontally into DISPLAY space, matching the front-camera preview.
 */
@Singleton
class VisionEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cameraSettings: CameraSettings,
) : VisionSource {

    private val config = ScanConfig()

    private val _latest = MutableStateFlow<VisionFrame?>(null)
    override val latest: StateFlow<VisionFrame?> = _latest.asStateFlow()
    private val _fps = MutableStateFlow(0f)
    override val fps: StateFlow<Float> = _fps.asStateFlow()

    /** Mean brightness of the latest frame, 0..1 (for [QualityChecker]). */
    private val _luma = MutableStateFlow(1f)
    val luma: StateFlow<Float> = _luma.asStateFlow()

    /** True while the pose model runs on the GPU delegate (false = CPU fallback). For debug display. */
    @Volatile var usingGpu: Boolean = false
        private set

    /** Name of the active pose model ("full" or "lite"). For debug display. */
    @Volatile var modelName: String = "full"
        private set

    @Volatile private var segEnabled = false
    override fun setSegmentationEnabled(enabled: Boolean) {
        segEnabled = enabled
        if (!enabled) segResult = null
    }

    /** Analyzer to attach to the CameraX ImageAnalysis (call from a single background executor). */
    val analyzer: ImageAnalysis.Analyzer = ImageAnalysis.Analyzer { image -> analyze(image) }

    // ---- state guarded by [lock] (analysis thread + stop()) ----
    private val lock = Any()
    private var landmarker: PoseLandmarker? = null
    private var useLite = false
    // CPU only: on this device family (Snapdragon / Android 17) the GPU delegate returns a corrupted person mask
    // (values ~1e38, ~0.3 % of the frame), which made every scan frame fail with "mask area not sane".
    private var gpuAllowed = false
    private var resScale = 1f
    private var rawBmp: Bitmap? = null
    private var frameBmp: Bitmap? = null
    private var frameCanvas: Canvas? = null
    private val matrix = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var lastTs = -1L
    private var frameCounter = 0L

    // ---- results ----
    private val smoother = PoseSmoother()
    @Volatile private var curW = 0
    @Volatile private var curH = 0
    private class SegResult(val mask: PersonMask, val category: CategoryFrame)
    @Volatile private var segResult: SegResult? = null

    // ---- fps / adaptive quality ----
    private var winStart = 0L
    private var winCount = 0
    private var lowWindows = 0
    @Volatile private var degrade = false

    // ---- colour snapshots keyed by frame timestamp, so the (async) pose mask pairs with the exact pixels it was
    // computed from. Guarded by [lock]. At most a few entries.
    private val pixelSnapshots = LinkedHashMap<Long, IntArray>()

    // =========================================================================================================
    private fun analyze(image: ImageProxy) {
        try {
            synchronized(lock) {
                val lm = ensureLandmarker() ?: return
                if (degrade) applyDegrade(lm)
                val bmp = toUprightBitmap(image) ?: return
                curW = bmp.width; curH = bmp.height
                var ts = image.imageInfo.timestamp / 1_000_000L
                if (ts <= lastTs) ts = lastTs + 1
                lastTs = ts
                if (segEnabled && frameCounter % SEG_EVERY == 0L) {
                    val px = IntArray(bmp.width * bmp.height)
                    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                    pixelSnapshots[ts] = px
                    while (pixelSnapshots.size > 4) pixelSnapshots.remove(pixelSnapshots.keys.first())
                }
                val mp = BitmapImageBuilder(bmp).build()
                try {
                    (landmarker ?: return).detectAsync(mp, ts)
                } catch (e: Exception) {
                    Log.w(TAG, "detectAsync failed", e)
                }
                frameCounter++
            }
        } catch (e: Throwable) {
            Log.e(TAG, "analyze failed", e)
        } finally {
            image.close()
        }
    }

    private fun ensureLandmarker(): PoseLandmarker? {
        landmarker?.let { return it }
        val model = if (useLite) "pose_landmarker_lite.task" else "pose_landmarker_full.task"
        var created: PoseLandmarker? = null
        if (gpuAllowed) {
            created = tryCreateLandmarker(model, Delegate.GPU)
            if (created == null) gpuAllowed = false
        }
        if (created == null) created = tryCreateLandmarker(model, Delegate.CPU)
        usingGpu = created != null && gpuAllowed
        modelName = if (useLite) "lite" else "full"
        landmarker = created
        return created
    }

    private fun tryCreateLandmarker(model: String, delegate: Delegate): PoseLandmarker? = try {
        val base = BaseOptions.builder().setModelAssetPath("models/$model").setDelegate(delegate).build()
        val opts = PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumPoses(1)
            .setOutputSegmentationMasks(true)
            .setMinPoseDetectionConfidence(0.5f)
            .setMinPosePresenceConfidence(0.5f)
            .setMinTrackingConfidence(0.5f)
            .setResultListener { result, _ -> onPoseResult(result) }
            .setErrorListener { e -> Log.w(TAG, "pose error", e) }
            .build()
        PoseLandmarker.createFromOptions(context, opts)
    } catch (e: Throwable) {
        Log.w(TAG, "PoseLandmarker create failed ($model, $delegate)", e)
        null
    }

    /** Called when FPS stays low: first switch to the lite model, then shrink the analysis resolution. */
    private fun applyDegrade(lm: PoseLandmarker) {
        degrade = false
        if (!useLite) {
            Log.i(TAG, "FPS low: switching to lite model")
            useLite = true
            runCatching { lm.close() }
            landmarker = null
            ensureLandmarker()
        } else if (resScale > 0.6f) {
            resScale *= 0.8f
            Log.i(TAG, "FPS low: analysis scale $resScale")
        }
    }

    // ---- frame conversion ----------------------------------------------------------------------------------
    /** RGBA ImageProxy -> upright, downscaled, UN-mirrored bitmap (reused). */
    private fun toUprightBitmap(image: ImageProxy): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val w = image.width
        val h = image.height
        val rot = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
        val buf = plane.buffer
        val rowPx = plane.rowStride / 4

        // luma estimate from a sparse grid of the raw buffer
        _luma.value = sampleLuma(buf, plane.rowStride, w, h)

        var raw = rawBmp
        if (raw == null || raw.width != rowPx || raw.height != h) {
            raw?.recycle()
            raw = Bitmap.createBitmap(rowPx, h, Bitmap.Config.ARGB_8888)
            rawBmp = raw
        }
        buf.rewind()
        raw.copyPixelsFromBuffer(buf)

        val uw = if (rot % 180 == 0) w else h
        val uh = if (rot % 180 == 0) h else w
        val target = max(config.analysisWidth, config.analysisHeight).toFloat() * resScale
        val scale = min(1f, target / max(uw, uh))
        val ow = max(16, (((uw * scale).roundToInt() + 15) / 16) * 16)
        val oh = max(16, (((uh * scale).roundToInt() + 15) / 16) * 16)

        var out = frameBmp
        if (out == null || out.width != ow || out.height != oh) {
            out?.recycle()
            out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
            frameBmp = out
            frameCanvas = Canvas(out)
        }
        matrix.reset()
        matrix.postTranslate(-w / 2f, -h / 2f)
        matrix.postRotate(rot.toFloat())
        matrix.postScale(scale, scale)
        matrix.postTranslate(ow / 2f, oh / 2f)
        val c = frameCanvas ?: return null
        c.save()
        c.concat(matrix)
        c.clipRect(0f, 0f, w.toFloat(), h.toFloat()) // drop row-stride padding columns
        c.drawBitmap(raw, 0f, 0f, paint)
        c.restore()
        return out
    }

    private fun sampleLuma(buf: java.nio.ByteBuffer, rowStride: Int, w: Int, h: Int): Float {
        var sum = 0L
        var n = 0
        val stepX = max(1, w / 40)
        val stepY = max(1, h / 30)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val i = y * rowStride + x * 4
                if (i + 2 < buf.limit()) {
                    val r = buf.get(i).toInt() and 0xFF
                    val g = buf.get(i + 1).toInt() and 0xFF
                    val b = buf.get(i + 2).toInt() and 0xFF
                    sum += (r * 77 + g * 150 + b * 29) shr 8
                    n++
                }
                x += stepX
            }
            y += stepY
        }
        return if (n == 0) 1f else sum.toFloat() / n / 255f
    }

    // ---- pose result ---------------------------------------------------------------------------------------
    private fun onPoseResult(result: PoseLandmarkerResult) {
        val w = curW
        val h = curH
        val mirror = cameraSettings.useFront.value
        val lms = result.landmarks().firstOrNull()
        val wls = result.worldLandmarks().firstOrNull()
        val raw: PoseFrame = if (lms != null && wls != null && lms.size == Lm.COUNT && wls.size == Lm.COUNT) {
            PoseFrame(
                timestampMs = result.timestampMs(),
                image = lms.map {
                    Landmark(if (mirror) 1f - it.x() else it.x(), it.y(), it.z(), it.visibility().orElse(0f))
                },
                world = wls.map {
                    WorldLandmark(it.x(), it.y(), it.z(), it.visibility().orElse(0f))
                },
                frameWidth = w, frameHeight = h,
            )
        } else {
            PoseFrame(result.timestampMs(), emptyList(), emptyList(), w, h)
        }
        val pose = synchronized(smoother) { smoother.smooth(raw) }
        if (segEnabled && raw.hasPerson) buildSegmentation(result, raw, mirror)
        val seg = segResult
        _latest.value = VisionFrame(pose, seg?.mask, seg?.category)
        updateFps()
    }

    private fun updateFps() {
        val now = System.nanoTime()
        if (winStart == 0L) winStart = now
        winCount++
        val dt = now - winStart
        if (dt >= 1_000_000_000L) {
            val f = winCount * 1e9f / dt
            _fps.value = f
            winStart = now; winCount = 0
            if (f < MIN_FPS) {
                if (++lowWindows >= LOW_WINDOWS_BEFORE_DEGRADE) { degrade = true; lowWindows = 0 }
            } else lowWindows = 0
        }
    }

    // ---- segmentation (from the pose model's own person mask) ----------------------------------------------
    /**
     * Turns the pose result's float person mask + the exact pixels of that frame into [PersonMask] and a
     * [CategoryFrame] (hair / skin / clothes via [CategoryBuilder]), all in display space.
     */
    private var segLogCount = 0

    private fun buildSegmentation(result: PoseLandmarkerResult, rawPose: PoseFrame, mirror: Boolean) {
        try {
            val masks = result.segmentationMasks().orElse(null) ?: return
            val m = masks.firstOrNull() ?: return
            val w = m.width
            val h = m.height
            val px = synchronized(lock) { pixelSnapshots.remove(result.timestampMs()) } ?: return
            if (px.size != w * h) return
            val fb = ByteBufferExtractor.extract(m).duplicate().order(java.nio.ByteOrder.nativeOrder())
            fb.rewind()
            val probs = FloatArray(w * h)
            fb.asFloatBuffer().get(probs)
            if (com.p2m.bodyscan.BuildConfig.DEBUG && segLogCount++ % 30 == 0) {
                var mx = 0f; var sum = 0.0; var over = 0
                for (p in probs) { if (p > mx) mx = p; sum += p; if (p >= 0.5f) over++ }
                Log.d(TAG, "SEGSTAT ${w}x${h} max=$mx mean=${sum / probs.size} over0.5=${over * 100f / probs.size}% cap=${fb.capacity()}")
            }
            var person = CategoryBuilder.threshold(probs)
            var argb = px
            if (mirror) {
                person = CategoryBuilder.mirror(person, w, h)
                argb = CategoryBuilder.mirror(px, w, h)
            }
            val category = CategoryBuilder.build(person, w, h, rawPose)
            segResult = SegResult(PersonMask(w, h, person), CategoryFrame(w, h, category, argb))
        } catch (e: Throwable) {
            Log.w(TAG, "segmentation from pose mask failed", e)
        }
    }

    // ---- lifecycle -----------------------------------------------------------------------------------------
    /** Releases MediaPipe objects and clears state. Safe to call repeatedly; the engine restarts lazily on the next frame. */
    fun stop() {
        synchronized(lock) {
            runCatching { landmarker?.close() }
            landmarker = null
            rawBmp?.recycle(); rawBmp = null
            frameBmp?.recycle(); frameBmp = null
            frameCanvas = null
            lastTs = -1L
            pixelSnapshots.clear()
            winStart = 0L; winCount = 0; lowWindows = 0; degrade = false
        }
        synchronized(smoother) { smoother.reset() }
        segResult = null
        _latest.value = null
        _fps.value = 0f
    }

    private companion object {
        const val TAG = "VisionEngine"
        const val SEG_EVERY = 2L
        const val SEG_LONG_SIDE = 256
        const val MIN_FPS = 12f
        const val LOW_WINDOWS_BEFORE_DEGRADE = 4
    }
}
