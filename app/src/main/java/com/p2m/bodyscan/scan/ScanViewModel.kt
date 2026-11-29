package com.p2m.bodyscan.scan

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.p2m.bodyscan.R
import com.p2m.bodyscan.avatar.FaceAsset
import com.p2m.bodyscan.core.ScanCapture
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.core.ScanRequest
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.measure.MeasurementEngine
import com.p2m.bodyscan.vision.VisionSource
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the screen renders. */
data class ScanUiState(
    val state: ScanState = ScanState.Start,
    val steps: List<ScanStepType> = emptyList(),
    /** Smoothed body yaw (see [AngleMath]), null when no person / no shoulders. */
    val yawDeg: Float? = null,
    /** 0..1 progress of the stable hold for the current step. */
    val holdProgress: Float = 0f,
    val personVisible: Boolean = false,
    /** False while the person is in view but head or feet are cut off by the frame (the step waits until they step back). */
    val wholeBody: Boolean = true,
)

/** One-shot results for the screen to turn into callbacks. */
sealed interface ScanUiEvent {
    data class Finished(val outcome: ScanOutcome) : ScanUiEvent
    data class Failed(@StringRes val messageRes: Int) : ScanUiEvent
    data object Cancelled : ScanUiEvent
}

@HiltViewModel
class ScanViewModel @Inject constructor(
    private val vision: VisionSource,
    private val measurementEngine: MeasurementEngine,
    private val savedState: SavedStateHandle,
) : ViewModel() {

    /** Latest analysed frame, for overlays. */
    val frames: StateFlow<VisionFrame?> get() = vision.latest

    private val _ui = MutableStateFlow(ScanUiState())
    val uiState: StateFlow<ScanUiState> = _ui.asStateFlow()

    private val eventChannel = Channel<ScanUiEvent>(Channel.BUFFERED)
    val events: Flow<ScanUiEvent> = eventChannel.receiveAsFlow()

    private var config = ScanConfig()
    private var request = ScanRequest()
    private var machine: ScanStateMachine? = null
    private var model: ScanModel? = null
    private val store = FrameCaptureStore(capacity = 5)
    private val smoother = AngleSmoother()
    private var tickJob: Job? = null
    private var processingStarted = false
    private var face: FaceAsset? = null
    @Volatile private var wholeBody = true
    private var terminalHandled = false

    private var lastFrame: VisionFrame? = null
    private var lastFrameSeenMs = 0L
    private var lastPoseTs = Long.MIN_VALUE
    private var yaw: Float? = null
    private var meanVis = 0f

    /**
     * Idempotent: recomposition and rotation call this again and must not restart the scan.
     * After process death the ViewModel is new but [SavedStateHandle] remembers a scan was running: the flow
     * returns to Start (plan section 12) by emitting [ScanUiEvent.Cancelled].
     */
    fun start(request: ScanRequest, config: ScanConfig = ScanConfig()) {
        if (machine != null) return
        if (savedState.get<Boolean>(KEY_STARTED) == true) {
            machine = ScanStateMachine(emptyList(), config)
            model = machine!!.initial().copy(state = ScanState.Cancelled)
            publish(now())
            handleTerminal(ScanState.Cancelled)
            return
        }
        savedState[KEY_STARTED] = true
        this.config = config
        this.request = request
        val m = ScanStateMachine(ScanStateMachine.stepsFor(config, request.includeFace), config)
        machine = m
        model = m.initial()
        vision.setSegmentationEnabled(true)
        val t = now()
        dispatch(ScanInput.Begin)
        dispatch(ScanInput.PositionReady(t)) // Position screen already ran before this screen
        tickJob = viewModelScope.launch {
            while (isActive) {
                tick()
                delay(TICK_MS)
            }
        }
    }

    fun cancel() = dispatch(ScanInput.Cancel)

    /** Called by the face step composable when it is done (asset or null for generic fallback). */
    fun onFaceDone(asset: FaceAsset?) {
        face = asset
        dispatch(ScanInput.FaceDone)
    }

    private fun tick() {
        val now = now()
        val frame = vision.latest.value
        if (frame !== lastFrame) { lastFrame = frame; lastFrameSeenMs = now }
        val fresh = frame != null && now - lastFrameSeenMs <= STALE_MS && frame.pose.hasPerson
        var newPose = false
        if (fresh && frame!!.pose.timestampMs != lastPoseTs) {
            lastPoseTs = frame.pose.timestampMs
            newPose = true
            val raw = AngleMath.yawDeg(frame.pose)
            yaw = raw?.let { smoother.update(now / 1000.0, it) }
            meanVis = StepCondition.meanVisibility(frame.pose.image)
        } else if (!fresh) {
            yaw = null
        }
        val step = (model?.state as? ScanState.Step)
        wholeBody = !fresh || StepCondition.wholeBodyInFrame(frame!!)
        val met = step != null && fresh && wholeBody &&
            StepCondition.isMet(step.type, yaw, meanVis, config)
        val before = model?.state
        dispatch(ScanInput.Frame(now, met))
        val after = model?.state
        // Keep the best frames while the condition holds (includes the first met frame).
        if (step != null && met && newPose) store.offer(step.type, frame!!)
        if (after is ScanState.Step && after.phase == StepPhase.RETRY && before is ScanState.Step && before.phase != StepPhase.RETRY) {
            store.clearStep(after.type)
        }
        publish(now)
    }

    private fun dispatch(input: ScanInput) {
        val m = machine ?: return
        val old = model ?: return
        val new = m.reduce(old, input)
        model = new
        val s = new.state
        if (s != old.state) {
            when {
                s is ScanState.Processing && !processingStarted -> startProcessing()
                s.isTerminal -> handleTerminal(s)
            }
        }
        publish(now())
    }

    private fun publish(now: Long) {
        val m = model ?: return
        val hold = if (m.state is ScanState.Step) m.detector.progress(now) else 0f
        _ui.value = ScanUiState(
            state = m.state,
            steps = machine?.steps.orEmpty(),
            yawDeg = yaw,
            holdProgress = hold,
            personVisible = yaw != null || (lastFrame?.pose?.hasPerson == true && now - lastFrameSeenMs <= STALE_MS),
            wholeBody = wholeBody,
        )
    }

    private fun startProcessing() {
        processingStarted = true
        val capture = ScanCapture(request.heightCm, request.weightKg, store.snapshot())
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { measurementEngine.compute(capture, config).getOrThrow() }.onFailure {
                    android.util.Log.e("ScanProcessing", "measurement failed; frames per step = ${capture.frames.mapValues { e -> e.value.size }}", it)
                }
            }
            val body = result.getOrNull()?.let { r ->
                withContext(Dispatchers.Default) {
                    runCatching {
                        val skin = face?.let { com.p2m.bodyscan.avatar.FaceSkin.estimate(it) } ?: r.colors.skin
                        com.p2m.bodyscan.avatar.BodyTextureFactory.build(capture.frames, request.heightCm, skin, face, r.colors)
                    }.getOrNull()
                }
            }
            store.clear() // memory only: drop frames as soon as measurement is done
            val r = result.getOrNull()
            when {
                r == null -> dispatch(ScanInput.ProcessingFailed(ScanErrorReason.PROCESSING_FAILED))
                r.measurements.confidence < MIN_CONFIDENCE -> {
                    android.util.Log.e("ScanProcessing", "confidence too low: ${r.measurements.confidence}")
                    dispatch(ScanInput.ProcessingFailed(ScanErrorReason.LOW_CONFIDENCE))
                }
                else -> {
                    dispatch(ScanInput.ProcessingSucceeded)
                    if (model?.state is ScanState.Result) eventChannel.trySend(ScanUiEvent.Finished(ScanOutcome(r, face, body, request.gender)))
                }
            }
        }
    }

    private fun handleTerminal(s: ScanState) {
        if (terminalHandled) return
        terminalHandled = true
        tickJob?.cancel()
        store.clear()
        runCatching { vision.setSegmentationEnabled(false) }
        when (s) {
            is ScanState.Cancelled -> eventChannel.trySend(ScanUiEvent.Cancelled)
            is ScanState.Error -> eventChannel.trySend(
                ScanUiEvent.Failed(
                    when (s.reason) {
                        ScanErrorReason.STEP_TIMEOUT -> R.string.scan_error_timeout
                        ScanErrorReason.PROCESSING_FAILED -> R.string.scan_error_processing
                        ScanErrorReason.LOW_CONFIDENCE -> R.string.scan_error_low_confidence
                    }
                )
            )
            else -> Unit // Result: Finished event is sent by startProcessing
        }
    }

    override fun onCleared() {
        tickJob?.cancel()
        store.clear()
        runCatching { vision.setSegmentationEnabled(false) }
    }

    private fun now(): Long = System.nanoTime() / 1_000_000

    private companion object {
        const val KEY_STARTED = "scan_started"
        const val TICK_MS = 66L
        const val STALE_MS = 700L
        const val MIN_CONFIDENCE = 0.25f
    }
}
