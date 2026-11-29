package com.p2m.bodyscan.ui

import androidx.lifecycle.ViewModel
import com.p2m.bodyscan.camera.StillCapturer
import com.p2m.bodyscan.core.ScanOutcome
import com.p2m.bodyscan.core.ScanRequest
import com.p2m.bodyscan.vision.VisionSource
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Holds the in-memory (never persisted) scan request and outcome shared between screens. */
@HiltViewModel
class AppViewModel @Inject constructor(
    val stillCapturer: StillCapturer,
    val vision: VisionSource,
    val cameraSettings: com.p2m.bodyscan.camera.CameraSettings,
) : ViewModel() {
    var request: ScanRequest = ScanRequest()
    var outcome: ScanOutcome? = null
    var errorMessageRes: Int? = null
    var errorMessage: String? = null

    fun clearOutcome() {
        outcome?.face?.clear()
        outcome?.body?.clear()
        outcome = null
    }

    override fun onCleared() {
        clearOutcome()
    }
}
