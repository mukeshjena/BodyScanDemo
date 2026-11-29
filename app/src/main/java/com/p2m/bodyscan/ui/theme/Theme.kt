package com.p2m.bodyscan.ui.theme

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val Scheme = darkColorScheme(
    primary = DesignTokens.Accent, onPrimary = DesignTokens.Background,
    background = DesignTokens.Background, onBackground = DesignTokens.OnBackground,
    surface = DesignTokens.Surface, onSurface = DesignTokens.OnBackground,
    surfaceVariant = DesignTokens.SurfaceHigh, onSurfaceVariant = DesignTokens.OnBackgroundMuted,
    outline = DesignTokens.Hairline,
    outlineVariant = DesignTokens.Hairline,
    error = DesignTokens.Error,
)

@Composable
fun BodyScanTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = Scheme) {
        Surface(modifier = Modifier.fillMaxSize(), color = DesignTokens.Background, content = content)
    }
