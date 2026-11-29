package com.p2m.bodyscan.camera

import android.graphics.Bitmap

/**
 * Full-resolution still capture (CameraX ImageCapture, maximum quality). Implemented by the camera agent,
 * consumed by the face agent. The returned bitmap is upright and mirrored like the preview is NOT applied:
 * it is the true (unmirrored) image so the face is not flipped. Returns null on failure.
 */
interface StillCapturer {
    suspend fun captureStill(): Bitmap?
}
