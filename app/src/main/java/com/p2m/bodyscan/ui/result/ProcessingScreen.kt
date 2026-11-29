package com.p2m.bodyscan.ui.result

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.p2m.bodyscan.R
import com.p2m.bodyscan.ui.theme.DesignTokens

/** "Building your 3D model…" with an animated loader. Purely visual; the caller decides when to leave. */
@Composable
fun ProcessingScreen(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "processing")
    val spin by transition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "spin",
    )
    val spinSlow by transition.animateFloat(
        initialValue = 360f, targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "spinSlow",
    )
    val pulse by transition.animateFloat(
        initialValue = 0.45f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(850), RepeatMode.Reverse),
        label = "pulse",
    )

    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(DesignTokens.ViewerGradientTop, DesignTokens.ViewerGradientBottom)))
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
                val accent = DesignTokens.Accent
                val dim = DesignTokens.AccentDim
                Canvas(Modifier.size(150.dp)) {
                    val stroke = 4.dp.toPx()
                    val inset = stroke
                    val outer = Size(size.width - 2 * inset, size.height - 2 * inset)
                    drawArc(
                        color = accent.copy(alpha = 0.16f), startAngle = 0f, sweepAngle = 360f, useCenter = false,
                        topLeft = Offset(inset, inset), size = outer, style = Stroke(stroke),
                    )
                    drawArc(
                        color = accent, startAngle = spin, sweepAngle = 105f, useCenter = false,
                        topLeft = Offset(inset, inset), size = outer, style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                    val inner = Size(outer.width - 28.dp.toPx(), outer.height - 28.dp.toPx())
                    val innerTopLeft = Offset(inset + 14.dp.toPx(), inset + 14.dp.toPx())
                    drawArc(
                        color = dim, startAngle = spinSlow, sweepAngle = 75f, useCenter = false,
                        topLeft = innerTopLeft, size = inner, style = Stroke(stroke * 0.7f, cap = StrokeCap.Round),
                    )
                }
                Icon(
                    Icons.Filled.AccessibilityNew, contentDescription = null,
                    tint = DesignTokens.Accent, modifier = Modifier.size(56.dp).alpha(pulse),
                )
            }
            Spacer(Modifier.height(28.dp))
            Text(
                stringResource(R.string.res_processing_title),
                style = MaterialTheme.typography.titleLarge, color = DesignTokens.OnBackground,
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.res_processing_subtitle),
                style = MaterialTheme.typography.bodyMedium, color = DesignTokens.OnBackgroundMuted,
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
}
