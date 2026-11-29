package com.p2m.bodyscan.face

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.p2m.bodyscan.R
import com.p2m.bodyscan.avatar.FaceAsset
import com.p2m.bodyscan.camera.StillCapturer
import com.p2m.bodyscan.core.FaceConfig
import com.p2m.bodyscan.ui.theme.DesignTokens
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.VisionSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

private const val ATTEMPT_WINDOW_MS = 10_000L
private const val CAPTURE_INTERVAL_MS = 700L
private const val FAIL_MESSAGE_MS = 2_500L

/**
 * Step 5 content (the camera preview already runs behind it; only overlays and guidance are drawn here).
 *
 * Gating strategy (deliberate): gate on REAL stills from [stillCapturer], one every ~700 ms, and accept the first one
 * that passes. Rationale: VisionFrame carries no bitmap, the pose model's face points are too coarse for angle,
 * blink and sharpness checks, and the quality that matters (sharpness, face width in px, cheek lighting) is that
 * of the photo that will actually be unwrapped, so passing the gate on that very still guarantees the texture is
 * built from a frame that was already verified (no gate-on-preview / texture-from-other-frame mismatch).
 * The only use of [vision] is a cheap pre-filter: when the pose model sees the person and the eyes are tiny
 * (person still far away) we show "come closer" without paying for a capture.
 *
 * Attempts: each of up to [FaceConfig.maxAttempts] attempts is a 10 s window of captures; if no still passes
 * within the window the attempt is spent. After the last one we show the standard-face message and call onDone(null).
 *
 * [initialStill] (FaceCaptureMode.STILL_AT_FRONT_STEP): a still taken earlier by the scan; it is tried first and
 * recycled by this composable. On gate failure the normal close-up flow takes over.
 */
@Composable
fun FaceStep(
    stillCapturer: StillCapturer,
    vision: VisionSource,
    config: FaceConfig,
    onDone: (FaceAsset?) -> Unit,
    initialStill: Bitmap? = null,
) {
    val context = LocalContext.current
    val pipeline = remember(config) { FacePipeline(context, config) }
    DisposableEffect(pipeline) { onDispose { pipeline.close() } }
    val currentOnDone by rememberUpdatedState(onDone)

    var attempt by remember { mutableIntStateOf(1) }
    var hint by remember { mutableStateOf<Int?>(null) }
    var passed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(pipeline) {
        // Try a still handed over by the scan first.
        if (initialStill != null) {
            val r = withContext(Dispatchers.Default) { pipeline.process(initialStill) }
            initialStill.recycle()
            if (r is FaceResult.Success) {
                passed = true; hint = R.string.face_ready
                currentOnDone(r.asset); return@LaunchedEffect
            }
        }
        for (a in 1..config.maxAttempts) {
            attempt = a
            val start = System.currentTimeMillis()
            while (isActive && System.currentTimeMillis() - start < ATTEMPT_WINDOW_MS) {
                if (personTooFar(vision)) {
                    hint = R.string.face_hint_too_small
                    delay(CAPTURE_INTERVAL_MS); continue
                }
                val still = stillCapturer.captureStill()
                if (still == null) {
                    hint = R.string.face_hint_capture_failed
                    delay(CAPTURE_INTERVAL_MS); continue
                }
                // From the second attempt on, accept any single clear face: a slightly tilted, slightly soft real face is
                // far better for the avatar than falling back to the photo of the whole body.
                val result = try {
                    withContext(Dispatchers.Default) { pipeline.process(still, applyGate = a < 2) }
                } finally {
                    still.recycle()
                }
                when (result) {
                    is FaceResult.Success -> {
                        passed = true; hint = R.string.face_ready
                        currentOnDone(result.asset); return@LaunchedEffect
                    }
                    is FaceResult.Failure -> {
                        android.util.Log.i("FaceStep", "attempt $a rejected: ${result.gate?.reasons} ${result.error ?: ""}")
                        hint = result.gate?.primary?.let(::hintFor) ?: R.string.face_hint_capture_failed
                    }
                }
                delay(CAPTURE_INTERVAL_MS)
            }
        }
        failed = true
        delay(FAIL_MESSAGE_MS)
        currentOnDone(null)
    }

    FaceOverlay(
        passed = passed, failed = failed,
        hintText = when {
            failed -> stringResource(R.string.face_failed)
            hint != null -> stringResource(hint!!)
            else -> ""
        },
        attemptText = stringResource(R.string.face_attempt, attempt, config.maxAttempts),
    )
}

/** Pose model sees a person whose eyes are closer than ~4% of the frame width: far too far for a face still. */
private fun personTooFar(vision: VisionSource): Boolean {
    val pose = vision.latest.value?.pose ?: return false
    if (!pose.hasPerson) return false
    val l = pose.image[Lm.L_EYE]; val r = pose.image[Lm.R_EYE]
    if (l.visibility < 0.5f || r.visibility < 0.5f) return false
    val eyeDist = hypot((l.x - r.x) * pose.frameWidth, (l.y - r.y) * pose.frameHeight) / pose.frameWidth
    return abs(eyeDist) < 0.04f
}

private fun hintFor(r: FaceGateReason): Int = when (r) {
    FaceGateReason.NO_FACE -> R.string.face_hint_no_face
    FaceGateReason.MULTIPLE_FACES -> R.string.face_hint_multiple
    FaceGateReason.OUT_OF_FRAME -> R.string.face_hint_out_of_frame
    FaceGateReason.TOO_SMALL -> R.string.face_hint_too_small
    FaceGateReason.HEAD_YAW -> R.string.face_hint_yaw
    FaceGateReason.HEAD_PITCH -> R.string.face_hint_pitch
    FaceGateReason.HEAD_ROLL -> R.string.face_hint_roll
    FaceGateReason.EYES_CLOSED -> R.string.face_hint_eyes_closed
    FaceGateReason.MOUTH_OPEN -> R.string.face_hint_mouth_open
    FaceGateReason.TOO_BLURRY -> R.string.face_hint_blurry
    FaceGateReason.UNEVEN_LIGHT -> R.string.face_hint_uneven_light
    FaceGateReason.CLIPPED_LIGHT -> R.string.face_hint_clipped_light
}

@Composable
private fun FaceOverlay(passed: Boolean, failed: Boolean, hintText: String, attemptText: String) {
    val ringColor = when {
        passed -> DesignTokens.Success
        failed -> DesignTokens.Error
        else -> DesignTokens.Accent
    }
    Box(Modifier.fillMaxSize()) {
        Canvas(
            Modifier.fillMaxSize().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
        ) {
            drawRect(Color.Black.copy(alpha = 0.55f))
            val ovalW = size.width * 0.66f
            val ovalH = ovalW * 1.3f
            val tl = Offset((size.width - ovalW) / 2f, size.height * 0.46f - ovalH / 2f)
            drawOval(Color.Black, tl, Size(ovalW, ovalH), blendMode = BlendMode.Clear)
            drawOval(ringColor, tl, Size(ovalW, ovalH), style = Stroke(width = 3.dp.toPx()))
        }
        Column(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp)
                .align(Alignment.TopCenter),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(R.string.face_instruction),
                color = DesignTokens.OnBackground, fontSize = 18.sp, textAlign = TextAlign.Center,
            )
            Text(attemptText, color = DesignTokens.OnBackgroundMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Text(
            hintText,
            color = if (failed) DesignTokens.Error else if (passed) DesignTokens.Success else DesignTokens.Warning,
            fontSize = 20.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 32.dp)
                .align(Alignment.BottomCenter),
        )
    }
}
