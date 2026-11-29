package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.vision.Landmark

/** Frame ranking helpers (pure). */
object FrameQuality {
    fun meanVisibility(image: List<Landmark>): Float =
        if (image.isEmpty()) 0f else image.map { it.visibility }.average().toFloat()

    /** Variance of the 4-neighbour Laplacian of the luminance. Higher = sharper. Returns 0 for tiny images. */
    fun laplacianVariance(argb: IntArray, width: Int, height: Int): Double {
        if (width < 3 || height < 3 || argb.size < width * height) return 0.0
        val lum = FloatArray(width * height) {
            val c = argb[it]
            0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        }
        var sum = 0.0
        var sumSq = 0.0
        var n = 0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val i = row + x
                val l = lum[i - 1] + lum[i + 1] + lum[i - width] + lum[i + width] - 4f * lum[i]
                sum += l; sumSq += l * l; n++
            }
        }
        val mean = sum / n
        return sumSq / n - mean * mean
    }

    /** Sharpness mapped to 0..1 (saturating); 0.5 when unknown. */
    fun sharpnessScore(variance: Double?): Float =
        if (variance == null) 0.5f else (variance / (variance + 100.0)).toFloat()

    /** Combined rank score in 0..1: visibility dominates, sharpness modulates. */
    fun score(frame: VisionFrame): Float {
        val vis = meanVisibility(frame.pose.image)
        val cat = frame.category
        val sharp = sharpnessScore(cat?.let { laplacianVariance(it.argb, it.width, it.height) })
        return vis * (0.5f + 0.5f * sharp)
    }
}

/** In-memory store of the best [capacity] frames per step. Memory only. Thread-safe. */
class FrameCaptureStore(private val capacity: Int = 5) {
    private val frames = HashMap<ScanStepType, MutableList<CapturedFrame>>()

    @Synchronized
    fun offer(type: ScanStepType, frame: VisionFrame, quality: Float = FrameQuality.score(frame)): Boolean {
        val list = frames.getOrPut(type) { ArrayList() }
        if (list.size >= capacity && quality <= list.last().quality) return false
        list.add(CapturedFrame(frame, quality))
        list.sortByDescending { it.quality }
        while (list.size > capacity) list.removeAt(list.size - 1)
        return true
    }

    /** Best-first copy of everything held. */
    @Synchronized
    fun snapshot(): Map<ScanStepType, List<CapturedFrame>> = frames.mapValues { it.value.toList() }

    @Synchronized fun count(type: ScanStepType): Int = frames[type]?.size ?: 0

    @Synchronized fun clearStep(type: ScanStepType) { frames.remove(type) }

    @Synchronized fun clear() { frames.clear() }
}
