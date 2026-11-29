package com.p2m.bodyscan.vision

import com.p2m.bodyscan.core.VisionFrame
import kotlinx.coroutines.flow.StateFlow

/**
 * What the rest of the app sees of the camera + ML pipeline. Implemented by the vision agent
 * (VisionEngine, Hilt singleton). Pose is smoothed (One-Euro). Mask/category may lag the pose by a few frames
 * and may be null until the first segmentation result.
 */
interface VisionSource {
    /** Latest analysed frame, or null before the first result / when stopped. */
    val latest: StateFlow<VisionFrame?>

    /** Measured analysis throughput, frames per second (for debug overlay and the 20 FPS acceptance check). */
    val fps: StateFlow<Float>

    /** Enable the heavier segmentation only when needed (Position and Scan screens need it). */
    fun setSegmentationEnabled(enabled: Boolean)
}
