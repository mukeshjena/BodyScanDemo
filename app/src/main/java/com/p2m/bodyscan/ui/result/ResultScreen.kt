package com.p2m.bodyscan.ui.result

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.p2m.bodyscan.R
import com.p2m.bodyscan.avatar.AvatarParams
import com.p2m.bodyscan.avatar.AvatarViewer
import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.measure.BodyMeasurements
import com.p2m.bodyscan.ui.theme.DesignTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Result: full-screen interactive 3D avatar with an animated studio loader until GPU upload completes,
 * a subtle 2D-only screen-space scan overlay, and a Velvet-styled measurement sheet that starts
 * minimized at the bottom in portrait view and pulls up on drag or tap.
 */
@OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
@Composable
fun ResultScreen(outcome: ScanOutcome, onScanAgain: () -> Unit) {
    val params = remember(outcome) {
        AvatarParams.from(outcome.result.measurements, outcome.result.colors, outcome.face, outcome.body, outcome.result.torso, outcome.result.head).copy(gender = outcome.gender)
    }
    val activity = LocalContext.current.findActivity()
    DisposableEffect(outcome) {
        onDispose {
            // A rotation recreates the activity but keeps the same outcome: only wipe the face when really leaving.
            if (activity?.isChangingConfigurations != true) { outcome.face?.clear(); outcome.body?.clear() }
        }
    }
    val scanAgain = {
        outcome.face?.clear(); outcome.body?.clear()
        onScanAgain()
    }
    var modelReady by remember(params) { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize().background(DesignTokens.ViewerGradientBottom)) {
        val wsc = WindowSizeClass.calculateFromSize(DpSize(maxWidth, maxHeight))
        val sidePanel = maxWidth > maxHeight || wsc.widthSizeClass == WindowWidthSizeClass.Expanded
        if (sidePanel) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    AvatarViewer(params, Modifier.fillMaxSize(), onReady = { modelReady = it })
                    if (modelReady) ScanOverlay2D(Modifier.fillMaxSize())
                    if (modelReady) GestureHint(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(bottom = 12.dp))
                    androidx.compose.animation.AnimatedVisibility(visible = !modelReady, enter = fadeIn(), exit = fadeOut(tween(300))) {
                        ProcessingScreen(Modifier.fillMaxSize())
                    }
                }
                Surface(
                    color = DesignTokens.Surface,
                    border = BorderStroke(1.dp, DesignTokens.Hairline),
                    modifier = Modifier.widthIn(min = 280.dp, max = 380.dp).fillMaxHeight(),
                ) {
                    Column(
                        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        ResultCardContent(outcome.result.measurements, twoColumns = true, onScanAgain = scanAgain)
                    }
                }
            }
        } else {
            var sheetExpanded by rememberSaveable { mutableStateOf(false) }
            var dragAccPx by remember { mutableFloatStateOf(0f) }
            val dragThresholdPx = with(LocalDensity.current) { 28.dp.toPx() }

            Box(Modifier.fillMaxSize()) {
                AvatarViewer(params, Modifier.fillMaxSize(), onReady = { modelReady = it })
                if (modelReady) ScanOverlay2D(Modifier.fillMaxSize())

                if (modelReady && !sheetExpanded) {
                    GestureHint(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 92.dp, start = 16.dp, end = 16.dp),
                    )
                }

                // Bottom Velvet measurement sheet: minimized initially in portrait, pull up (or tap) to expand.
                Surface(
                    color = DesignTokens.Surface.copy(alpha = 0.96f),
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    border = BorderStroke(1.dp, DesignTokens.Hairline),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .animateContentSize(animationSpec = tween(260))
                        .pointerInput(sheetExpanded) {
                            detectVerticalDragGestures(
                                onDragStart = { dragAccPx = 0f },
                                onVerticalDrag = { _, dragAmount ->
                                    dragAccPx += dragAmount
                                    if (!sheetExpanded && dragAccPx < -dragThresholdPx) {
                                        sheetExpanded = true
                                        dragAccPx = 0f
                                    } else if (sheetExpanded && dragAccPx > dragThresholdPx) {
                                        sheetExpanded = false
                                        dragAccPx = 0f
                                    }
                                },
                            )
                        },
                ) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Column(
                            Modifier
                                .widthIn(max = 560.dp)
                                .navigationBarsPadding()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            PortraitSheetHandleRow(
                                m = outcome.result.measurements,
                                expanded = sheetExpanded,
                                onToggle = { sheetExpanded = !sheetExpanded },
                            )
                            androidx.compose.animation.AnimatedVisibility(visible = sheetExpanded) {
                                Column(
                                    Modifier.padding(bottom = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    ResultCardContent(
                                        m = outcome.result.measurements,
                                        twoColumns = false,
                                        showTitle = false,
                                        onScanAgain = scanAgain,
                                    )
                                }
                            }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(visible = !modelReady, enter = fadeIn(), exit = fadeOut(tween(320))) {
                    ProcessingScreen(Modifier.fillMaxSize())
                }
            }
        }
    }
}

/**
 * Pure 2D screen-space scanning animation layered above the 3D viewport (never projected/wrapped onto the 3D mesh).
 * Draws a subtle tapered cyan-white horizontal laser beam gliding across the frame plus clean corner reticles.
 */
@Composable
private fun ScanOverlay2D(modifier: Modifier = Modifier) {
    var timeMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameMillis { timeMs = it }
    }
    val density = LocalDensity.current
    val beamPx = with(density) { 1.75.dp.toPx() }
    val bloomHalfPx = with(density) { 10.dp.toPx() }
    val washPx = with(density) { 46.dp.toPx() }
    val tickLen = with(density) { 14.dp.toPx() }
    val inset = with(density) { 16.dp.toPx() }

    Canvas(modifier) {
        val period = 3800f
        val phase = ((timeMs % period.toLong()) / period)
        val tri = 0.5f - 0.5f * cos(phase * 2f * PI.toFloat())
        val topY = size.height * 0.10f
        val botY = size.height * 0.80f
        val goingDown = phase < 0.5f
        val y = topY + (botY - topY) * tri
        val edgeFade = (minOf(tri, 1f - tri) / 0.08f).coerceIn(0f, 1f)
        val x0 = size.width * 0.08f
        val x1 = size.width * 0.92f
        val accent = DesignTokens.Accent

        val cx = size.width * 0.5f
        val washMidY = if (goingDown) y - washPx * 0.48f else y + washPx * 0.48f
        withTransform({ scale(scaleX = (x1 - x0) * 0.52f, scaleY = washPx * 0.68f, pivot = Offset(cx, washMidY)) }) {
            drawCircle(
                brush = Brush.radialGradient(
                    0f to accent.copy(alpha = 0.11f * edgeFade),
                    0.55f to accent.copy(alpha = 0.04f * edgeFade),
                    1f to Color.Transparent,
                    center = Offset(cx, washMidY),
                    radius = 1f,
                ),
                center = Offset(cx, washMidY),
                radius = 1f,
            )
        }

        val beamBrush = Brush.horizontalGradient(
            0f to Color.Transparent,
            0.22f to accent.copy(alpha = 0.24f * edgeFade),
            0.5f to accent.copy(alpha = 0.55f * edgeFade),
            0.78f to accent.copy(alpha = 0.24f * edgeFade),
            1f to Color.Transparent,
            startX = x0,
            endX = x1,
        )
        drawLine(
            brush = beamBrush,
            start = Offset(x0, y),
            end = Offset(x1, y),
            strokeWidth = bloomHalfPx,
            cap = StrokeCap.Round,
        )

        drawLine(
            brush = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.28f to accent.copy(alpha = 0.45f * edgeFade),
                0.5f to Color.White.copy(alpha = 0.72f * edgeFade),
                0.72f to accent.copy(alpha = 0.45f * edgeFade),
                1f to Color.Transparent,
                startX = x0,
                endX = x1,
            ),
            start = Offset(x0, y),
            end = Offset(x1, y),
            strokeWidth = beamPx,
            cap = StrokeCap.Round,
        )

        val tc = accent.copy(alpha = 0.26f)
        val st = with(density) { 1.5.dp.toPx() }
        val r = size.width - inset
        val t = inset + size.height * 0.04f
        val b = size.height * 0.84f
        drawLine(tc, Offset(inset, t), Offset(inset + tickLen, t), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(inset, t), Offset(inset, t + tickLen), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(r, t), Offset(r - tickLen, t), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(r, t), Offset(r, t + tickLen), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(inset, b), Offset(inset + tickLen, b), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(inset, b), Offset(inset, b - tickLen), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(r, b), Offset(r - tickLen, b), strokeWidth = st, cap = StrokeCap.Round)
        drawLine(tc, Offset(r, b), Offset(r, b - tickLen), strokeWidth = st, cap = StrokeCap.Round)
    }
}

@Composable
private fun PortraitSheetHandleRow(m: BodyMeasurements, expanded: Boolean, onToggle: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onToggle).padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .width(38.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(50))
                .background(DesignTokens.Hairline),
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.res_title),
                style = MaterialTheme.typography.titleMedium,
                color = DesignTokens.OnBackground,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = DesignTokens.SurfaceHigh,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, DesignTokens.Hairline),
                ) {
                    Text(
                        stringResource(R.string.res_summary_compact, m.heightCm.roundToInt(), m.weightKg.roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                        color = DesignTokens.OnBackgroundMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp,
                    contentDescription = stringResource(if (expanded) R.string.res_collapse_cd else R.string.res_expand_cd),
                    tint = DesignTokens.OnBackgroundMuted,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun GestureHint(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = DesignTokens.Surface.copy(alpha = 0.78f),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, DesignTokens.Hairline),
    ) {
        Text(
            stringResource(R.string.res_gesture_hint),
            style = MaterialTheme.typography.labelSmall,
            color = DesignTokens.OnBackgroundMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun ResultCardContent(
    m: BodyMeasurements,
    twoColumns: Boolean,
    showTitle: Boolean = true,
    onScanAgain: () -> Unit,
) {
    if (showTitle) {
        Text(
            stringResource(R.string.res_title),
            style = MaterialTheme.typography.titleLarge,
            color = DesignTokens.OnBackground,
        )
    }
    val stats = listOf(
        R.string.res_height to stringResource(R.string.res_value_cm, m.heightCm.roundToInt()),
        R.string.res_weight to stringResource(R.string.res_value_kg, m.weightKg.roundToInt()),
        R.string.res_shoulder to stringResource(R.string.res_value_cm, m.shoulderWidth.roundToInt()),
        R.string.res_chest to stringResource(R.string.res_value_cm, m.chest.roundToInt()),
        R.string.res_waist to stringResource(R.string.res_value_cm, m.waist.roundToInt()),
        R.string.res_hip to stringResource(R.string.res_value_cm, m.hip.roundToInt()),
    )
    val perRow = if (twoColumns) 2 else 3
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        stats.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (label, value) -> StatTile(stringResource(label), value, Modifier.weight(1f)) }
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    Text(
        stringResource(R.string.res_approx_label),
        style = MaterialTheme.typography.labelMedium,
        color = DesignTokens.OnBackgroundMuted,
    )
    Text(
        stringResource(R.string.res_disclaimer),
        style = MaterialTheme.typography.bodySmall,
        color = DesignTokens.OnBackgroundMuted,
    )
    Button(
        onClick = onScanAgain,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = DesignTokens.Accent, contentColor = DesignTokens.Background),
    ) {
        Text(stringResource(R.string.res_scan_again), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = DesignTokens.SurfaceHigh,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, DesignTokens.Hairline),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = DesignTokens.OnBackgroundMuted)
            Text(value, style = MaterialTheme.typography.titleMedium, color = DesignTokens.OnBackground)
        }
    }
}
