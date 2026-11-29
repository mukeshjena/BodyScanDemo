package com.p2m.bodyscan.ui.position

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.p2m.bodyscan.R
import com.p2m.bodyscan.camera.CameraPreviewHost
import com.p2m.bodyscan.camera.DisplayMapping
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.ui.theme.DesignTokens
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PoseFrame
import com.p2m.bodyscan.vision.QualityHint

/**
 * Live preview with a body-outline guide and a floor mark. Calls [onReady] after the person has been correctly
 * positioned for ScanConfig.positionHoldMillis. Camera permission must already be granted.
 */
@Composable
fun PositionScreen(
    onReady: () -> Unit,
    onCancel: () -> Unit,
    config: ScanConfig = ScanConfig(),
    viewModel: PositionViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val readyCb by rememberUpdatedState(onReady)

    LaunchedEffect(viewModel) {
        viewModel.start(config)
        viewModel.ready.collect { readyCb() }
    }

    val ok = state.hint == QualityHint.OK
    val guideColor = if (ok) DesignTokens.Success else DesignTokens.OnBackground.copy(alpha = 0.7f)

    BoxWithConstraints(Modifier.fillMaxSize().background(DesignTokens.Background)) {
        val landscape = maxWidth > maxHeight

        CameraPreviewHost(
            modifier = Modifier.fillMaxSize(),
            fillCrop = false,
            onBindFailed = { viewModel.onCameraFailed() },
        )

        Canvas(Modifier.fillMaxSize()) {
            val pose = state.frame?.pose
            val (dw, dh) = if (pose != null && pose.frameWidth > 0) pose.frameWidth.toFloat() to pose.frameHeight.toFloat()
            else DisplayMapping.defaultFrameSize(size.width, size.height)
            val map = DisplayMapping(dw, dh, size.width, size.height, fill = false)
            drawGuide(map, guideColor)
            if (config.debugSkeleton && pose != null) drawSkeleton(pose, map)
        }

        // top bar: cancel
        IconButton(
            onClick = onCancel,
            modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(8.dp),
        ) {
            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.pos_cancel), tint = DesignTokens.OnBackground)
        }

        // hint card: bottom in portrait, left side in landscape
        Column(
            modifier = Modifier
                .align(if (landscape) Alignment.CenterStart else Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(16.dp)
                .then(if (landscape) Modifier.widthIn(max = maxWidth * 0.3f) else Modifier.fillMaxWidth()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.cameraFailed) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = DesignTokens.Surface.copy(alpha = 0.94f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, DesignTokens.Hairline),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.pos_camera_error),
                            color = DesignTokens.Error,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Button(onClick = onCancel) { Text(stringResource(R.string.pos_cancel)) }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = DesignTokens.Surface.copy(alpha = 0.90f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, DesignTokens.Hairline),
                ) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(hintText(state.hint)),
                            color = if (ok) DesignTokens.Success else DesignTokens.OnBackground,
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (ok) {
                            LinearProgressIndicator(
                                progress = { state.holdProgress },
                                modifier = Modifier.fillMaxWidth(),
                                color = DesignTokens.Success,
                                trackColor = DesignTokens.SurfaceHigh,
                            )
                        } else {
                            Text(
                                stringResource(R.string.pos_instruction),
                                color = DesignTokens.OnBackgroundMuted,
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            if (config.debugSkeleton) {
                val info = remember(state.fps) { viewModel.debugInfo() }
                val parts = info.split(" · ")
                Text(
                    stringResource(R.string.pos_debug_fps, state.fps, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" }),
                    color = DesignTokens.Warning,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private fun hintText(h: QualityHint): Int = when (h) {
    QualityHint.OK -> R.string.pos_hint_ok
    QualityHint.NO_PERSON -> R.string.pos_hint_no_person
    QualityHint.STEP_BACK -> R.string.pos_hint_step_back
    QualityHint.STEP_FORWARD -> R.string.pos_hint_step_forward
    QualityHint.MOVE_LEFT -> R.string.pos_hint_move_left
    QualityHint.MOVE_RIGHT -> R.string.pos_hint_move_right
    QualityHint.SHOW_FULL_BODY -> R.string.pos_hint_show_full_body
    QualityHint.TOO_DARK -> R.string.pos_hint_too_dark
    QualityHint.NOT_FACING_CAMERA -> R.string.pos_hint_not_facing
}

/** Body outline (head, torso, arms slightly away, legs) and an elliptical floor mark, sized from the preview content. */
private fun DrawScope.drawGuide(map: DisplayMapping, color: Color) {
    val cx = map.x(0.5f)
    val h = map.contentHeight * 0.84f
    val top = map.y(0.5f) - h / 2f - map.contentHeight * 0.02f
    fun px(dx: Float) = cx + dx * h
    fun py(fy: Float) = top + fy * h

    val stroke = Stroke(
        width = h * 0.006f + 2f,
        cap = StrokeCap.Round,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(h * 0.03f, h * 0.02f)),
    )
    // head
    drawCircle(color, radius = h * 0.055f, center = Offset(cx, py(0.065f)), style = stroke)
    // body (right side then mirrored)
    val path = Path().apply {
        moveTo(px(0.025f), py(0.122f))                    // neck
        lineTo(px(0.13f), py(0.17f))                      // shoulder
        lineTo(px(0.20f), py(0.46f))                      // hand, arm slightly away from body
        moveTo(px(0.13f), py(0.17f))
        lineTo(px(0.095f), py(0.50f))                     // hip
        lineTo(px(0.085f), py(0.97f))                     // outer leg to foot
        lineTo(px(0.02f), py(0.97f))
        lineTo(px(0.015f), py(0.52f))                     // inner leg up to crotch
        moveTo(px(-0.025f), py(0.122f))
        lineTo(px(-0.13f), py(0.17f))
        lineTo(px(-0.20f), py(0.46f))
        moveTo(px(-0.13f), py(0.17f))
        lineTo(px(-0.095f), py(0.50f))
        lineTo(px(-0.085f), py(0.97f))
        lineTo(px(-0.02f), py(0.97f))
        lineTo(px(-0.015f), py(0.52f))
        moveTo(px(-0.13f), py(0.17f))
        lineTo(px(0.13f), py(0.17f))                      // shoulder line
    }
    drawPath(path, color, style = stroke)
    // floor mark: ellipse under the feet
    val ew = h * 0.42f
    val eh = h * 0.07f
    drawOval(
        color = color,
        topLeft = Offset(cx - ew / 2f, py(0.985f) - eh / 2f),
        size = Size(ew, eh),
        style = Stroke(width = h * 0.008f + 2f),
    )
}

private val BONES = listOf(
    Lm.L_SHOULDER to Lm.R_SHOULDER, Lm.L_SHOULDER to Lm.L_ELBOW, Lm.L_ELBOW to Lm.L_WRIST,
    Lm.R_SHOULDER to Lm.R_ELBOW, Lm.R_ELBOW to Lm.R_WRIST, Lm.L_SHOULDER to Lm.L_HIP,
    Lm.R_SHOULDER to Lm.R_HIP, Lm.L_HIP to Lm.R_HIP, Lm.L_HIP to Lm.L_KNEE, Lm.L_KNEE to Lm.L_ANKLE,
    Lm.R_HIP to Lm.R_KNEE, Lm.R_KNEE to Lm.R_ANKLE, Lm.L_ANKLE to Lm.L_HEEL, Lm.R_ANKLE to Lm.R_HEEL,
)

private fun DrawScope.drawSkeleton(pose: PoseFrame, map: DisplayMapping) {
    if (!pose.hasPerson) return
    fun o(i: Int) = Offset(map.x(pose.image[i].x), map.y(pose.image[i].y))
    for ((a, b) in BONES) {
        val va = pose.image[a].visibility
        val vb = pose.image[b].visibility
        drawLine(
            if (minOf(va, vb) >= 0.6f) DesignTokens.Accent else DesignTokens.Warning,
            o(a), o(b), strokeWidth = 4f,
        )
    }
    for (i in 0 until Lm.COUNT) {
        drawCircle(
            if (pose.image[i].visibility >= 0.6f) DesignTokens.Accent else DesignTokens.Error,
            radius = 5f, center = o(i),
        )
    }
}
