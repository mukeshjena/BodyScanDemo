package com.p2m.bodyscan.ui.scan

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.p2m.bodyscan.camera.DisplayMapping
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.ui.theme.DesignTokens
import com.p2m.bodyscan.vision.Lm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** Must match how the camera preview is hosted (PreviewView FILL_CENTER = true, FIT_CENTER = false). */
const val PREVIEW_FILL = true

private val SKELETON_EDGES = listOf(
    Lm.L_SHOULDER to Lm.R_SHOULDER, Lm.L_SHOULDER to Lm.L_ELBOW, Lm.L_ELBOW to Lm.L_WRIST,
    Lm.R_SHOULDER to Lm.R_ELBOW, Lm.R_ELBOW to Lm.R_WRIST, Lm.L_SHOULDER to Lm.L_HIP,
    Lm.R_SHOULDER to Lm.R_HIP, Lm.L_HIP to Lm.R_HIP, Lm.L_HIP to Lm.L_KNEE, Lm.L_KNEE to Lm.L_ANKLE,
    Lm.R_HIP to Lm.R_KNEE, Lm.R_KNEE to Lm.R_ANKLE,
)

/**
 * Sweeping body ring drawn over the camera preview (plan section 9).
 * Geometry comes from [RingGeometry]; the body width per row comes from the person mask, or landmarks as fallback.
 */
@Composable
fun ScanRing(
    frames: StateFlow<VisionFrame?>,
    sweepMillis: Int,
    complete: Boolean,
    brightness: Float,
    debugSkeleton: Boolean,
    modifier: Modifier = Modifier,
) {
    var extent by remember { mutableStateOf(BodyExtent.DEFAULT) }
    var frameW by remember { mutableStateOf(480) }
    var frameH by remember { mutableStateOf(640) }
    var timeMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(frames) {
        frames.collect { f ->
            if (f == null) return@collect
            val e = withContext(Dispatchers.Default) {
                f.mask?.let { BodyExtent.fromMask(it) } ?: BodyExtent.fromPose(f.pose)
            }
            if (f.pose.frameHeight > 0 && f.pose.frameWidth > 0) { frameW = f.pose.frameWidth; frameH = f.pose.frameHeight }
            if (e != null) extent = extent.lerp(e, 0.4f)
        }
    }
    LaunchedEffect(Unit) {
        while (true) androidx.compose.runtime.withFrameMillis { timeMs = it }
    }
    val debugFrame = if (debugSkeleton) frames.collectAsState().value else null

    val density = LocalDensity.current
    val coreW = with(density) { DesignTokens.RingThicknessDp.dp.toPx() }
    val glowW = with(density) { DesignTokens.RingGlowDp.dp.toPx() }
    val beamHalfH = with(density) { 18.dp.toPx() }
    val washH = with(density) { 54.dp.toPx() }
    val color = if (complete) DesignTokens.Success else DesignTokens.Accent

    Canvas(modifier.fillMaxSize()) {
        val map = DisplayMapping(frameW, frameH, size.width, size.height, fill = PREVIEW_FILL)
        val aspect = frameW.toFloat() / frameH
        val rings = RingGeometry.compute(extent, aspect, timeMs, sweepMillis)
        for (r in rings.asReversed()) {
            val cx = map.x(r.cx)
            val cy = map.y(r.cy)
            val rx = (r.rx * map.contentWidth).coerceAtLeast(16f)
            val ry = r.ry * map.contentHeight
            val topLeft = Offset(cx - rx, cy - ry)
            val sz = Size(rx * 2, ry * 2)
            val a = r.alpha * brightness
            // Soft silhouette-fitted tapered laser beam & bloom inspired by the sweep reference.
            val beamBrush = androidx.compose.ui.graphics.Brush.horizontalGradient(
                0f to Color.Transparent,
                0.15f to color.copy(alpha = 0.25f * a),
                0.5f to Color.White.copy(alpha = 0.92f * a),
                0.85f to color.copy(alpha = 0.25f * a),
                1f to Color.Transparent,
                startX = cx - rx * 1.15f,
                endX = cx + rx * 1.15f,
            )
            drawRect(
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to color.copy(alpha = 0.14f * a),
                    0.5f to color.copy(alpha = 0.05f * a),
                    1f to Color.Transparent,
                    startY = cy,
                    endY = cy + washH,
                ),
                topLeft = Offset(cx - rx, cy - washH * 0.5f),
                size = Size(rx * 2, washH),
            )
            drawOval(color.copy(alpha = 0.08f * a), topLeft, sz, style = Stroke(glowW * 1.6f))
            drawOval(color.copy(alpha = 0.20f * a), topLeft, sz, style = Stroke(glowW * 0.75f))
            drawLine(
                brush = beamBrush,
                start = Offset(cx - rx * 1.15f, cy),
                end = Offset(cx + rx * 1.15f, cy),
                strokeWidth = beamHalfH * 0.35f,
                cap = StrokeCap.Round,
            )
            drawOval(color.copy(alpha = 0.90f * a), topLeft, sz, style = Stroke(coreW, cap = StrokeCap.Round))
        }
        debugFrame?.let { f ->
            val lm = f.pose.image
            if (lm.size == Lm.COUNT) {
                val c = Color.Yellow
                SKELETON_EDGES.forEach { (a, b) ->
                    drawLine(c, Offset(map.x(lm[a].x), map.y(lm[a].y)), Offset(map.x(lm[b].x), map.y(lm[b].y)), coreW)
                }
                lm.forEach { drawCircle(c, coreW * 1.5f, Offset(map.x(it.x), map.y(it.y))) }
            }
        }
    }
}
