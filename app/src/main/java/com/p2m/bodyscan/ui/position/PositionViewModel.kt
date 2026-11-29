package com.p2m.bodyscan.ui.position

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.vision.QualityChecker
import com.p2m.bodyscan.vision.QualityHint
import com.p2m.bodyscan.vision.VisionEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PositionUiState(
    val hint: QualityHint = QualityHint.NO_PERSON,
    /** 0..1 progress of the "hold still" countdown while the hint is OK. */
    val holdProgress: Float = 0f,
    val frame: VisionFrame? = null,
    val fps: Float = 0f,
    val cameraFailed: Boolean = false,
)

@HiltViewModel
class PositionViewModel @Inject constructor(
    private val vision: VisionEngine,
) : ViewModel() {

    private val _state = MutableStateFlow(PositionUiState())
    val state: StateFlow<PositionUiState> = _state.asStateFlow()

    private val readyChannel = Channel<Unit>(Channel.CONFLATED)
    /** Emits once when the person has been in position for ScanConfig.positionHoldMillis. */
    val ready = readyChannel.receiveAsFlow()

    private var started = false
    private var okSince = 0L
    private var lastOkAt = 0L
    private var fired = false

    fun start(config: ScanConfig) {
        if (started) return
        started = true
        vision.setSegmentationEnabled(true)
        val checker = QualityChecker(config.minLandmarkVisibility)
        viewModelScope.launch {
            vision.latest.collect { f ->
                val now = SystemClock.elapsedRealtime()
                val hint = if (f == null) QualityHint.NO_PERSON
                else checker.check(f.pose, f.mask, vision.luma.value)
                var progress = 0f
                if (hint == QualityHint.OK) {
                    if (okSince == 0L) okSince = now
                    lastOkAt = now
                    progress = ((now - okSince).toFloat() / config.positionHoldMillis).coerceIn(0f, 1f)
                    if (!fired && now - okSince >= config.positionHoldMillis) {
                        fired = true
                        readyChannel.trySend(Unit)
                    }
                } else if (okSince != 0L && now - lastOkAt > GRACE_MS) {
                    okSince = 0L // tolerate brief single-frame dropouts
                } else if (okSince != 0L) {
                    progress = ((now - okSince).toFloat() / config.positionHoldMillis).coerceIn(0f, 1f)
                }
                _state.update { it.copy(hint = hint, holdProgress = progress, frame = f) }
            }
        }
        viewModelScope.launch {
            vision.fps.collect { v -> _state.update { it.copy(fps = v) } }
        }
    }

    fun onCameraFailed() = _state.update { it.copy(cameraFailed = true) }

    fun debugInfo(): String = "${vision.modelName} · ${if (vision.usingGpu) "GPU" else "CPU"}"

    private companion object { const val GRACE_MS = 300L }
}
