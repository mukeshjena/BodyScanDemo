package com.p2m.bodyscan.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.p2m.bodyscan.BuildConfig
import com.p2m.bodyscan.R
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.debug.DebugImageScreen
import com.p2m.bodyscan.face.FaceStep
import com.p2m.bodyscan.ui.permission.CameraPermissionGate
import com.p2m.bodyscan.ui.position.PositionScreen
import com.p2m.bodyscan.ui.result.DevSlidersScreen
import com.p2m.bodyscan.ui.result.ProcessingScreen
import com.p2m.bodyscan.ui.result.ResultScreen
import com.p2m.bodyscan.ui.scan.ScanScreen
import com.p2m.bodyscan.ui.start.StartScreen
import com.p2m.bodyscan.ui.theme.DesignTokens
import kotlinx.coroutines.delay

private enum class Screen { START, POSITION, SCAN, PROCESSING, RESULT, ERROR, DEV, DEBUG_IMAGE }

/** Minimum time the "Building your 3D model" screen is shown so the transition feels deliberate. */
private const val PROCESSING_MIN_MS = 2200L

/**
 * Simple state-driven navigation (the flow is linear, so no nav library is needed).
 * Screen + attempt counter are saveable; the outcome lives in memory only, so after process death
 * the app falls back to Start (nothing is persisted).
 */
@Composable
fun AppRoot(app: AppViewModel = hiltViewModel()) {
    var screen by rememberSaveable { mutableStateOf(Screen.START) }
    // Incremented per attempt so Position/Scan get fresh ViewModels' keys and states.
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    val useFront by app.cameraSettings.useFront.collectAsState()

    // Keep the screen on while the app is visible (kiosk-style demo).
    val view = LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    // Process death / missing data safety: results without an outcome go back to Start.
    if (screen == Screen.RESULT && app.outcome == null) screen = Screen.START
    if (screen == Screen.PROCESSING && app.outcome == null) screen = Screen.START

    fun goStart() {
        app.clearOutcome()
        attempt++
        screen = Screen.START
    }

    BackHandler(enabled = screen != Screen.START) {
        if (screen == Screen.DEV || screen == Screen.DEBUG_IMAGE) screen = Screen.START else goStart()
    }

    AnimatedContent(
        targetState = screen,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "screen",
    ) { current ->
        when (current) {
            Screen.START -> StartScreen(
                onStart = { req ->
                    app.request = req
                    attempt++
                    screen = Screen.POSITION
                },
                useFrontCamera = useFront,
                onCameraChange = { app.cameraSettings.setUseFront(it) },
                onOpenDevSliders = if (BuildConfig.DEBUG) ({ screen = Screen.DEV }) else null,
                onOpenImageTest = if (BuildConfig.DEBUG) ({ screen = Screen.DEBUG_IMAGE }) else null,
            )

            Screen.POSITION -> CameraPermissionGate(onBack = { goStart() }) {
                // Key by attempt so every attempt gets fresh state.
                androidx.compose.runtime.key(attempt) {
                    PositionScreen(
                        onReady = { screen = Screen.SCAN },
                        onCancel = { goStart() },
                    )
                }
            }

            Screen.SCAN -> androidx.compose.runtime.key(attempt) {
                ScanScreen(
                    request = app.request,
                    onFinished = { outcome ->
                        app.outcome = outcome
                        screen = Screen.RESULT
                    },
                    onCancelled = { goStart() },
                    onFailed = { msg ->
                        app.errorMessage = msg
                        screen = Screen.ERROR
                    },
                    faceStep = { onDone ->
                        FaceStep(
                            stillCapturer = app.stillCapturer,
                            vision = app.vision,
                            config = ScanConfig().face,
                            onDone = onDone,
                        )
                    },
                )
            }

            Screen.PROCESSING -> {
                ProcessingScreen()
                LaunchedEffect(Unit) {
                    delay(PROCESSING_MIN_MS)
                    screen = Screen.RESULT
                }
            }

            Screen.RESULT -> app.outcome?.let { outcome ->
                ResultScreen(outcome = outcome, onScanAgain = { goStart() })
            }

            Screen.ERROR -> Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.app_error_title), style = MaterialTheme.typography.headlineSmall)
                Text(
                    app.errorMessage.orEmpty(),
                    color = DesignTokens.OnBackgroundMuted, textAlign = TextAlign.Center,
                )
                Button(onClick = { goStart() }) { Text(stringResource(R.string.app_try_again)) }
            }

            Screen.DEV -> DevSlidersScreen(onClose = { screen = Screen.START })

            Screen.DEBUG_IMAGE -> DebugImageScreen(
                onClose = { screen = Screen.START },
                onViewAvatar = { o -> app.outcome = o; screen = Screen.RESULT },
            )
        }
    }
}
