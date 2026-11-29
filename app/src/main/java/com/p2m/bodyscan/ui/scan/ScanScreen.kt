package com.p2m.bodyscan.ui.scan

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.p2m.bodyscan.R
import com.p2m.bodyscan.avatar.FaceAsset
import com.p2m.bodyscan.camera.CameraPreviewHost
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.core.ScanRequest
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.scan.ScanState
import com.p2m.bodyscan.scan.ScanUiEvent
import com.p2m.bodyscan.scan.ScanViewModel
import com.p2m.bodyscan.scan.StepPhase
import com.p2m.bodyscan.scan.VoicePrompter
import com.p2m.bodyscan.ui.theme.DesignTokens

@StringRes
internal fun stepTextRes(type: ScanStepType): Int = when (type) {
    ScanStepType.FRONT -> R.string.scan_step_front
    ScanStepType.SIDE -> R.string.scan_step_side
    ScanStepType.BACK -> R.string.scan_step_back
    ScanStepType.FRONT_FINISH -> R.string.scan_step_front_finish
    ScanStepType.FACE -> R.string.scan_step_face
}

internal fun stepIcon(type: ScanStepType): ImageVector = when (type) {
    ScanStepType.FRONT, ScanStepType.FRONT_FINISH -> Icons.Filled.Person
    ScanStepType.SIDE -> Icons.AutoMirrored.Filled.RotateRight
    ScanStepType.BACK -> Icons.Filled.Autorenew
    ScanStepType.FACE -> Icons.Filled.Face
}

/**
 * Full-screen scan: camera background, ring, step banner, progress bar, cancel.
 * [faceStep] is rendered full-screen while the FACE step is active and must call its `onDone` exactly once.
 */
@Composable
fun ScanScreen(
    request: ScanRequest,
    onFinished: (ScanOutcome) -> Unit,
    onCancelled: () -> Unit,
    onFailed: (String) -> Unit,
    faceStep: @Composable (onDone: (FaceAsset?) -> Unit) -> Unit,
    modifier: Modifier = Modifier,
    config: ScanConfig = ScanConfig(),
    viewModel: ScanViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val ui by viewModel.uiState.collectAsStateWithLifecycle()
    val finished by rememberUpdatedState(onFinished)
    val cancelled by rememberUpdatedState(onCancelled)
    val failed by rememberUpdatedState(onFailed)

    LaunchedEffect(viewModel) { viewModel.start(request, config) }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { e ->
            when (e) {
                is ScanUiEvent.Finished -> finished(e.outcome)
                is ScanUiEvent.Failed -> failed(context.getString(e.messageRes))
                ScanUiEvent.Cancelled -> cancelled()
            }
        }
    }
    BackHandler { viewModel.cancel() }

    var voiceOn by rememberSaveable { mutableStateOf(config.voiceEnabled) }
    val voice = remember { VoicePrompter(context, voiceOn) }
    DisposableEffect(voice) { onDispose { voice.shutdown() } }
    LaunchedEffect(voiceOn) { voice.enabled = voiceOn }

    val step = ui.state as? ScanState.Step
    val retryPrompt = stringResource(R.string.scan_retry_prompt)
    val stepText = step?.let { stringResource(stepTextRes(it.type)) }
    LaunchedEffect(step?.index, step?.phase == StepPhase.RETRY, stepText) {
        if (step != null && stepText != null && step.phase != StepPhase.COMPLETED) {
            voice.speak(if (step.phase == StepPhase.RETRY) "$retryPrompt. $stepText" else stepText, force = step.phase == StepPhase.RETRY)
        }
    }

    Box(modifier.fillMaxSize().background(DesignTokens.Background)) {
        ScanCameraBackground()

        val inFace = step?.type == ScanStepType.FACE
        val processing = ui.state is ScanState.Processing
        if (inFace) {
            faceStep { asset -> viewModel.onFaceDone(asset) }
        } else {
            val ringActive = step != null || processing
            if (ringActive) {
                ScanRing(
                    frames = viewModel.frames,
                    sweepMillis = config.ringSweepMillis,
                    complete = processing,
                    brightness = if (step?.phase == StepPhase.HOLDING) 1f else 0.85f,
                    debugSkeleton = config.debugSkeleton,
                )
            }
            ScanOverlay(ui = ui, step = step, voiceOn = voiceOn, onToggleVoice = { voiceOn = !voiceOn }, onCancel = viewModel::cancel)
            if (processing) {
                Box(Modifier.fillMaxSize().background(DesignTokens.Background.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(color = DesignTokens.Success)
                        Text(stringResource(R.string.scan_processing), color = DesignTokens.OnBackground, style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

/** Camera feed behind the overlays; the ring uses [PREVIEW_FILL] to line up with it. */
@Composable
private fun ScanCameraBackground() {
    Box(Modifier.fillMaxSize().background(DesignTokens.Background)) {
        CameraPreviewHost(Modifier.fillMaxSize(), fillCrop = PREVIEW_FILL)
    }
}

@Composable
private fun ScanOverlay(
    ui: com.p2m.bodyscan.scan.ScanUiState,
    step: ScanState.Step?,
    voiceOn: Boolean,
    onToggleVoice: () -> Unit,
    onCancel: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp)) {
        val landscape = maxWidth > maxHeight
        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                NotSavedBadge()
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onToggleVoice) {
                    val d = stringResource(if (voiceOn) R.string.scan_voice_on else R.string.scan_voice_off)
                    Icon(
                        if (voiceOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff, contentDescription = d,
                        tint = DesignTokens.OnBackground,
                    )
                }
                TextButton(
                    onClick = onCancel,
                    colors = ButtonDefaults.textButtonColors(contentColor = DesignTokens.OnBackground),
                ) { Text(stringResource(R.string.scan_cancel)) }
            }
            if (step != null) {
                StepBanner(
                    step = step,
                    personVisible = ui.personVisible,
                    wholeBody = ui.wholeBody,
                    modifier = Modifier
                        .align(if (landscape) Alignment.Start else Alignment.CenterHorizontally)
                        .fillMaxWidth(if (landscape) 0.5f else 1f),
                )
            }
        }
        if (ui.steps.isNotEmpty()) {
            ScanProgressBar(
                steps = ui.steps.size,
                current = step?.index ?: ui.steps.size,
                currentFill = ui.holdProgress,
                modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 560.dp).fillMaxWidth(if (landscape) 0.6f else 1f),
            )
        }
        AnimatedVisibility(
            visible = step?.phase == StepPhase.COMPLETED,
            modifier = Modifier.align(Alignment.Center),
            enter = scaleIn(initialScale = 0.4f) + fadeIn(),
            exit = fadeOut(),
        ) { CheckBadge() }
    }
}

@Composable
private fun NotSavedBadge() {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(DesignTokens.Surface.copy(alpha = 0.75f))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.Filled.VideocamOff, null, tint = DesignTokens.OnBackgroundMuted, modifier = Modifier.size(16.dp))
        Text(stringResource(R.string.scan_not_saved), color = DesignTokens.OnBackgroundMuted, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun StepBanner(step: ScanState.Step, personVisible: Boolean, wholeBody: Boolean = true, modifier: Modifier = Modifier) {
    val retry = step.phase == StepPhase.RETRY
    val main = stringResource(if (retry) R.string.scan_retry_prompt else stepTextRes(step.type))
    val sub = when {
        retry -> stringResource(stepTextRes(step.type))
        step.phase == StepPhase.HOLDING -> stringResource(R.string.scan_hold_still)
        step.phase == StepPhase.COMPLETED -> stringResource(R.string.scan_step_done)
        !wholeBody -> stringResource(R.string.scan_whole_body_hint)
        !personVisible -> stringResource(R.string.scan_no_person)
        else -> null
    }
    Row(
        modifier.clip(RoundedCornerShape(20.dp))
            .background(DesignTokens.Surface.copy(alpha = 0.86f))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (retry) DesignTokens.Warning else DesignTokens.Accent),
            contentAlignment = Alignment.Center,
        ) { Icon(stepIcon(step.type), null, tint = DesignTokens.Background) }
        Column(Modifier.weight(1f)) {
            Text(main, color = DesignTokens.OnBackground, style = MaterialTheme.typography.titleMedium)
            if (sub != null) Text(sub, color = DesignTokens.OnBackgroundMuted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Start)
        }
    }
}

@Composable
internal fun ScanProgressBar(steps: Int, current: Int, currentFill: Float, modifier: Modifier = Modifier) {
    val cd = stringResource(R.string.scan_progress_cd, (current + 1).coerceAtMost(steps), steps)
    Row(
        modifier.semantics { contentDescription = cd },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(steps) { i ->
            Box(
                Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(DesignTokens.SurfaceHigh),
            ) {
                val fill = when {
                    i < current -> 1f
                    i == current -> currentFill
                    else -> 0f
                }
                if (fill > 0f) {
                    Box(
                        Modifier.fillMaxHeight().fillMaxWidth(fill)
                            .background(if (i < current) DesignTokens.Success else DesignTokens.Accent),
                    )
                }
            }
        }
    }
}

@Composable
private fun CheckBadge() {
    Box(
        Modifier.size(96.dp).clip(CircleShape).background(DesignTokens.Success),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Filled.Check, stringResource(R.string.scan_step_done), tint = DesignTokens.Background, modifier = Modifier.size(56.dp)) }
}
