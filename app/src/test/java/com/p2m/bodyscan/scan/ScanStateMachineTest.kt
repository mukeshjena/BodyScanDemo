package com.p2m.bodyscan.scan

import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.core.ScanStepType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanStateMachineTest {
    private val config = ScanConfig(stableMillis = 800, stepTimeoutMillis = 15_000, maxStepFailures = 3)
    private val steps = listOf(ScanStepType.FRONT, ScanStepType.SIDE)
    private val sm = ScanStateMachine(steps, config, completeDelayMs = 900, retryPromptMs = 3_000)

    private fun started(): ScanModel =
        sm.reduce(sm.reduce(sm.initial(), ScanInput.Begin), ScanInput.PositionReady(0))

    private fun feed(m0: ScanModel, from: Long, to: Long, met: Boolean): ScanModel {
        var m = m0
        var t = from
        while (t <= to) { m = sm.reduce(m, ScanInput.Frame(t, met)); t += 100 }
        return m
    }

    private fun phase(m: ScanModel) = (m.state as ScanState.Step).phase

    @Test fun beginAndPositionReady() {
        val m0 = sm.initial()
        assertEquals(ScanState.Start, m0.state)
        val m1 = sm.reduce(m0, ScanInput.Begin)
        assertEquals(ScanState.Positioning, m1.state)
        assertEquals(
            ScanState.Step(0, ScanStepType.FRONT, StepPhase.WAITING),
            sm.reduce(m1, ScanInput.PositionReady(0)).state,
        )
    }

    @Test fun holdThenCompleteThenAdvance() {
        var m = feed(started(), 0, 400, true)
        assertEquals(StepPhase.HOLDING, phase(m))
        m = feed(m, 500, 900, true)
        assertEquals(StepPhase.COMPLETED, phase(m))
        m = feed(m, 1000, 1900, false)
        assertEquals(ScanState.Step(1, ScanStepType.SIDE, StepPhase.WAITING), m.state)
    }

    @Test fun brokenHoldResets() {
        var m = feed(started(), 0, 500, true)
        m = feed(m, 600, 1200, false)
        assertEquals(StepPhase.WAITING, phase(m))
        m = feed(m, 1300, 1900, true)
        assertEquals(StepPhase.HOLDING, phase(m))
    }

    @Test fun shortDropoutIsTolerated() {
        var m = feed(started(), 0, 400, true)
        m = feed(m, 500, 600, false)
        m = feed(m, 700, 900, true)
        assertEquals(StepPhase.COMPLETED, phase(m))
    }

    @Test fun timeoutGoesToRetryThenAutoRetries() {
        var m = feed(started(), 0, 14_900, false)
        assertEquals(StepPhase.WAITING, phase(m))
        m = sm.reduce(m, ScanInput.Frame(15_000, false))
        assertEquals(StepPhase.RETRY, phase(m))
        assertEquals(1, m.failures)
        m = sm.reduce(m, ScanInput.Frame(17_000, false))
        assertEquals(StepPhase.RETRY, phase(m))
        m = sm.reduce(m, ScanInput.Frame(18_000, false))
        assertEquals(StepPhase.WAITING, phase(m))
        assertEquals(18_000L, m.stepStartMs)
    }

    @Test fun explicitRetry() {
        var m = sm.reduce(feed(started(), 0, 14_900, false), ScanInput.Frame(15_000, false))
        m = sm.reduce(m, ScanInput.Retry(15_500))
        assertEquals(StepPhase.WAITING, phase(m))
        assertEquals(1, m.failures)
    }

    @Test fun retryIgnoredOutsideRetryPhase() {
        val m = started()
        assertEquals(m, sm.reduce(m, ScanInput.Retry(100)))
    }

    @Test fun threeFailuresIsError() {
        var m = started()
        var t = 0L
        repeat(3) {
            t += 15_000
            m = sm.reduce(m, ScanInput.Frame(t, false))
            if (m.state is ScanState.Step) { t += 3_000; m = sm.reduce(m, ScanInput.Frame(t, false)) }
        }
        assertEquals(ScanState.Error(ScanErrorReason.STEP_TIMEOUT, ScanStepType.FRONT), m.state)
    }

    @Test fun timeoutDoesNotFireMidHold() {
        var m = feed(started(), 0, 14_300, false)
        m = feed(m, 14_400, 14_900, true)
        m = sm.reduce(m, ScanInput.Frame(15_000, true))
        assertTrue(phase(m) != StepPhase.RETRY)
        m = sm.reduce(m, ScanInput.Frame(15_300, true))
        assertEquals(StepPhase.COMPLETED, phase(m))
    }

    @Test fun failuresResetAfterSuccess() {
        var m = sm.reduce(feed(started(), 0, 14_900, false), ScanInput.Frame(15_000, false))
        m = sm.reduce(m, ScanInput.Retry(15_000))
        m = feed(m, 15_100, 16_000, true)
        m = feed(m, 16_100, 17_100, false)
        assertEquals(0, m.failures)
        assertEquals(1, (m.state as ScanState.Step).index)
    }

    @Test fun cancelFromAnywhere() {
        assertEquals(ScanState.Cancelled, sm.reduce(sm.initial(), ScanInput.Cancel).state)
        assertEquals(ScanState.Cancelled, sm.reduce(started(), ScanInput.Cancel).state)
        val retry = sm.reduce(feed(started(), 0, 14_900, false), ScanInput.Frame(15_000, false))
        assertEquals(ScanState.Cancelled, sm.reduce(retry, ScanInput.Cancel).state)
        val cancelled = sm.reduce(started(), ScanInput.Cancel)
        assertEquals(cancelled, sm.reduce(cancelled, ScanInput.Frame(0, true)))
    }

    @Test fun fullFlowWithFace() {
        val s = ScanStateMachine(ScanStateMachine.stepsFor(ScanConfig(), includeFace = true), ScanConfig())
        assertEquals(
            listOf(ScanStepType.FRONT, ScanStepType.SIDE, ScanStepType.BACK, ScanStepType.FRONT_FINISH, ScanStepType.FACE),
            s.steps,
        )
        var m = s.reduce(s.reduce(s.initial(), ScanInput.Begin), ScanInput.PositionReady(0))
        var t = 0L
        while (m.state is ScanState.Step && (m.state as ScanState.Step).type != ScanStepType.FACE) {
            m = s.reduce(m, ScanInput.Frame(t, true)); t += 100
        }
        assertEquals(ScanStepType.FACE, (m.state as ScanState.Step).type)
        m = s.reduce(m, ScanInput.Frame(t + 600_000, false)) // no timeout in the externally handled step
        assertEquals(ScanStepType.FACE, (m.state as ScanState.Step).type)
        m = s.reduce(m, ScanInput.FaceDone)
        assertEquals(ScanState.Processing, m.state)
        m = s.reduce(m, ScanInput.ProcessingSucceeded)
        assertEquals(ScanState.Result, m.state)
    }

    @Test fun noFaceGoesStraightToProcessing() {
        val s = ScanStateMachine(ScanStateMachine.stepsFor(ScanConfig(), includeFace = false), ScanConfig())
        assertTrue(ScanStepType.FACE !in s.steps)
        var m = s.reduce(s.reduce(s.initial(), ScanInput.Begin), ScanInput.PositionReady(0))
        var t = 0L
        while (m.state is ScanState.Step) { m = s.reduce(m, ScanInput.Frame(t, true)); t += 100 }
        assertEquals(ScanState.Processing, m.state)
    }

    @Test fun processingFailure() {
        val s = ScanStateMachine(listOf(ScanStepType.FRONT), ScanConfig())
        var m = s.reduce(s.reduce(s.initial(), ScanInput.Begin), ScanInput.PositionReady(0))
        var t = 0L
        while (m.state is ScanState.Step) { m = s.reduce(m, ScanInput.Frame(t, true)); t += 100 }
        m = s.reduce(m, ScanInput.ProcessingFailed(ScanErrorReason.LOW_CONFIDENCE))
        assertEquals(ScanState.Error(ScanErrorReason.LOW_CONFIDENCE), m.state)
    }

    @Test fun stablePoseDetector() {
        var d = StablePoseDetector(800)
        assertTrue(!d.isStable(0))
        d = d.update(0, true).update(400, true)
        assertEquals(0.5f, d.progress(400), 1e-4f)
        d = d.update(800, true)
        assertTrue(d.isStable(800))
        d = d.update(1500, false)
        assertTrue(!d.isHolding)
    }
}
