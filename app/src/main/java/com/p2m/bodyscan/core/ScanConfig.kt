package com.p2m.bodyscan.core

/** One place for every tunable. Pure data so it is unit-testable and can be overridden in debug. */
data class ScanConfig(
    val steps: List<ScanStepType> = listOf(
        ScanStepType.FRONT, ScanStepType.SIDE, ScanStepType.BACK, ScanStepType.FRONT_FINISH
    ),
    val includeFaceStep: Boolean = true,
    val stableMillis: Long = 800,
    val stepTimeoutMillis: Long = 15_000,
    val maxStepFailures: Int = 3,
    val positionHoldMillis: Long = 1_000,
    val minLandmarkVisibility: Float = 0.6f,
    val frontMaxAngleDeg: Float = 10f,
    val finishMaxAngleDeg: Float = 15f,
    val sideAngleRangeDeg: ClosedFloatingPointRange<Float> = 80f..100f,
    val backAngleRangeDeg: ClosedFloatingPointRange<Float> = 170f..190f,
    val analysisWidth: Int = 640,
    val analysisHeight: Int = 480,
    val ringSweepMillis: Int = 2500,
    val chestRowRatio: Float = 0.28f,      // fraction of shoulder->hip distance below the shoulders
    val waistRowRatio: Float = 0.62f,
    val measurementCorrection: MeasurementCorrection = MeasurementCorrection(),
    val face: FaceConfig = FaceConfig(),
    val debugSkeleton: Boolean = false,
    val voiceEnabled: Boolean = true,
)

data class MeasurementCorrection(
    val shoulder: Float = 1f, val chest: Float = 1f, val waist: Float = 1f,
    val hip: Float = 1f, val thigh: Float = 1f,
)

data class FaceConfig(
    val captureMode: FaceCaptureMode = FaceCaptureMode.CLOSEUP_STEP,
    /** Real people are never perfectly frontal: yaw/pitch up to 22 degrees is fine, roll (head tilt) up to 30 (it is easy to undo). */
    val maxAngleDeg: Float = 22f,
    val maxRollDeg: Float = 30f,
    val minFaceWidthPx: Int = 220,
    val minSharpness: Double = 35.0,
    val maxCheekBrightnessRatio: Float = 1.7f,
    val maxAttempts: Int = 3,
    val textureSize: Int = 1024,
    val fadeStartDeg: Float = 60f,
)

enum class FaceCaptureMode { CLOSEUP_STEP, STILL_AT_FRONT_STEP }

enum class ScanStepType { FRONT, SIDE, BACK, FRONT_FINISH, FACE }
