package com.p2m.bodyscan.core

import com.p2m.bodyscan.avatar.FaceAsset
import com.p2m.bodyscan.measure.BodyMeasurements
import com.p2m.bodyscan.measure.ColorPalette
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.PoseFrame

/** One analysed camera frame. All 2D data is in DISPLAY space (upright, mirrored for the front camera). */
class VisionFrame(
    val pose: PoseFrame,
    val mask: PersonMask?,
    val category: CategoryFrame?,
)

/** A frame kept by the scan for measurement. Memory only. */
class CapturedFrame(val frame: VisionFrame, val quality: Float)

/** Everything the measurement engine needs. Memory only; cleared after processing. */
class ScanCapture(
    val heightCm: Float,
    val weightKg: Float,
    val frames: Map<ScanStepType, List<CapturedFrame>>,
)

/** Output of the measurement engine. */
data class MeasurementResult(val measurements: BodyMeasurements, val colors: ColorPalette, val torso: com.p2m.bodyscan.measure.TorsoProfile? = null, val head: com.p2m.bodyscan.measure.HeadProfile? = null)

/** Complete result handed to the Result screen. */
class ScanOutcome(val result: MeasurementResult, val face: FaceAsset?, val body: com.p2m.bodyscan.avatar.BodyTexture? = null, val gender: Float = 1f)

/** User input from the Start screen. */
/** [gender]: 1 = male body, 0 = female body (selects the shape family of the 3D model). */
data class ScanRequest(val heightCm: Float = 170f, val weightKg: Float = 65f, val includeFace: Boolean = true, val gender: Float = 1f)
