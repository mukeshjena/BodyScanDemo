package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType

enum class StepPhase { WAITING, HOLDING, COMPLETED, RETRY }

enum class ScanErrorReason { STEP_TIMEOUT, PROCESSING_FAILED, LOW_CONFIDENCE }

sealed interface ScanState {
    data object Start : ScanState
    data object Positioning : ScanState
    data class Step(val index: Int, val type: ScanStepType, val phase: StepPhase) : ScanState
    data object Processing : ScanState
    data object Result : ScanState
    data class Error(val reason: ScanErrorReason, val step: ScanStepType? = null) : ScanState
    data object Cancelled : ScanState

    val isTerminal: Boolean get() = this is Result || this is Error || this is Cancelled
}

/** Inputs to the machine. All times are absolute milliseconds on one monotonic clock chosen by the caller. */
sealed interface ScanInput {
    data object Begin : ScanInput
    data class PositionReady(val nowMs: Long) : ScanInput
    /** A periodic observation: is the capture condition of the current step met right now? */
    data class Frame(val nowMs: Long, val conditionMet: Boolean) : ScanInput
    data class Retry(val nowMs: Long) : ScanInput
    /** The externally handled FACE step finished (asset or fallback). */
    data object FaceDone : ScanInput
    data object ProcessingSucceeded : ScanInput
    data class ProcessingFailed(val reason: ScanErrorReason) : ScanInput
    data object Cancel : ScanInput
}

/** Full machine model; [state] is what the UI shows, the rest is timing bookkeeping. */
data class ScanModel(
    val state: ScanState,
    val failures: Int,
    val stepStartMs: Long,
    val phaseStartMs: Long,
    val detector: StablePoseDetector,
)

/**
 * Pure transition logic: `reduce(model, input) -> model`. No clocks, no Android, fully unit-testable.
 */
class ScanStateMachine(
    val steps: List<ScanStepType>,
    private val config: ScanConfig = ScanConfig(),
    private val completeDelayMs: Long = 900,
    private val retryPromptMs: Long = 3_000,
) {
    fun initial() = ScanModel(ScanState.Start, 0, 0, 0, newDetector())

    private fun newDetector() = StablePoseDetector(config.stableMillis)

    private fun enterStep(index: Int, nowMs: Long): ScanModel =
        if (index >= steps.size) {
            ScanModel(ScanState.Processing, 0, nowMs, nowMs, newDetector())
        } else {
            ScanModel(ScanState.Step(index, steps[index], StepPhase.WAITING), 0, nowMs, nowMs, newDetector())
        }

    fun reduce(m: ScanModel, input: ScanInput): ScanModel {
        val s = m.state
        if (s.isTerminal) return m
        if (input is ScanInput.Cancel) return m.copy(state = ScanState.Cancelled)
        return when (input) {
            ScanInput.Begin -> if (s is ScanState.Start) m.copy(state = ScanState.Positioning) else m
            is ScanInput.PositionReady ->
                if (s is ScanState.Start || s is ScanState.Positioning) enterStep(0, input.nowMs) else m
            is ScanInput.Frame -> if (s is ScanState.Step) onFrame(m, s, input) else m
            is ScanInput.Retry -> if (s is ScanState.Step && s.phase == StepPhase.RETRY) retry(m, s, input.nowMs) else m
            ScanInput.FaceDone ->
                if (s is ScanState.Step && s.type == ScanStepType.FACE) {
                    m.copy(state = ScanState.Processing)
                } else m
            ScanInput.ProcessingSucceeded -> if (s is ScanState.Processing) m.copy(state = ScanState.Result) else m
            is ScanInput.ProcessingFailed ->
                if (s is ScanState.Processing) m.copy(state = ScanState.Error(input.reason)) else m
            ScanInput.Cancel -> m
        }
    }

    private fun retry(m: ScanModel, s: ScanState.Step, nowMs: Long) = m.copy(
        state = s.copy(phase = StepPhase.WAITING), stepStartMs = nowMs, phaseStartMs = nowMs, detector = newDetector(),
    )

    private fun onFrame(m: ScanModel, s: ScanState.Step, e: ScanInput.Frame): ScanModel {
        if (s.type == ScanStepType.FACE) return m // handled externally, no timeout here
        val now = e.nowMs
        return when (s.phase) {
            StepPhase.COMPLETED ->
                if (now - m.phaseStartMs >= completeDelayMs) enterStep(s.index + 1, now) else m
            StepPhase.RETRY ->
                if (now - m.phaseStartMs >= retryPromptMs) retry(m, s, now) else m
            StepPhase.WAITING, StepPhase.HOLDING -> {
                val det = m.detector.update(now, e.conditionMet)
                when {
                    det.isStable(now) -> m.copy(
                        state = s.copy(phase = StepPhase.COMPLETED), phaseStartMs = now, detector = det,
                    )
                    !det.isHolding && now - m.stepStartMs >= config.stepTimeoutMillis -> {
                        val failures = m.failures + 1
                        if (failures >= config.maxStepFailures) {
                            m.copy(state = ScanState.Error(ScanErrorReason.STEP_TIMEOUT, s.type), failures = failures, detector = det)
                        } else {
                            m.copy(
                                state = s.copy(phase = StepPhase.RETRY), failures = failures,
                                phaseStartMs = now, detector = det,
                            )
                        }
                    }
                    else -> m.copy(
                        state = s.copy(phase = if (det.isHolding) StepPhase.HOLDING else StepPhase.WAITING),
                        detector = det,
                    )
                }
            }
        }
    }

    companion object {
        /** Body steps from config (FACE removed) plus FACE last when requested. */
        fun stepsFor(config: ScanConfig, includeFace: Boolean): List<ScanStepType> =
            config.steps.filter { it != ScanStepType.FACE } +
                if (includeFace && config.includeFaceStep) listOf(ScanStepType.FACE) else emptyList()
    }
}
