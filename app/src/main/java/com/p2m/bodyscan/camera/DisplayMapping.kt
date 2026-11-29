package com.p2m.bodyscan.camera

import kotlin.math.max
import kotlin.math.min

/**
 * Maps normalized (0..1) DISPLAY-space analysis-frame coordinates (the coordinates of PoseFrame.image, PersonMask and
 * CategoryFrame) to pixel coordinates of the composable that hosts [CameraPreviewHost].
 *
 * The preview is a PreviewView with the same 4:3 aspect as the analysis frame:
 *  - [fill] = false  -> FIT_CENTER (default of CameraPreviewHost): the whole frame is visible, letterboxed.
 *  - [fill] = true   -> FILL_CENTER: the frame is cropped to fill the view.
 *
 * Usage inside a Canvas overlay that has the same size as the preview:
 * `val m = DisplayMapping(frame.frameWidth, frame.frameHeight, size.width, size.height, fill = false)`
 * then `Offset(m.x(lm.x), m.y(lm.y))`.
 * Pure Kotlin (no android imports) so it is unit-testable.
 */
class DisplayMapping(
    val frameWidth: Float,
    val frameHeight: Float,
    val viewWidth: Float,
    val viewHeight: Float,
    val fill: Boolean = false,
) {
    constructor(frameWidth: Int, frameHeight: Int, viewWidth: Float, viewHeight: Float, fill: Boolean = false) :
        this(frameWidth.toFloat(), frameHeight.toFloat(), viewWidth, viewHeight, fill)

    /** Pixels per frame pixel. */
    val scale: Float = if (frameWidth <= 0f || frameHeight <= 0f) 1f else {
        val sx = viewWidth / frameWidth
        val sy = viewHeight / frameHeight
        if (fill) max(sx, sy) else min(sx, sy)
    }

    /** Size of the whole frame in view pixels (can exceed the view when [fill]). */
    val contentWidth: Float = frameWidth * scale
    val contentHeight: Float = frameHeight * scale

    /** Top-left of the frame in view pixels (negative when cropped). */
    val offsetX: Float = (viewWidth - contentWidth) / 2f
    val offsetY: Float = (viewHeight - contentHeight) / 2f

    fun x(nx: Float): Float = offsetX + nx * contentWidth
    fun y(ny: Float): Float = offsetY + ny * contentHeight

    /** Inverse mapping: view pixel to normalized frame coordinate. */
    fun nx(px: Float): Float = if (contentWidth <= 0f) 0f else (px - offsetX) / contentWidth
    fun ny(py: Float): Float = if (contentHeight <= 0f) 0f else (py - offsetY) / contentHeight

    companion object {
        /** Aspect to assume before the first frame arrives: 3:4 in portrait views, 4:3 in landscape views. */
        fun defaultFrameSize(viewWidth: Float, viewHeight: Float): Pair<Float, Float> =
            if (viewWidth >= viewHeight) 640f to 480f else 480f to 640f
    }
}
