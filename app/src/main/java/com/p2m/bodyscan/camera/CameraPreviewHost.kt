package com.p2m.bodyscan.camera

import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.p2m.bodyscan.core.ScanConfig
import com.p2m.bodyscan.vision.VisionEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

@HiltViewModel
class CameraHostViewModel @Inject constructor(
    val vision: VisionEngine,
    val session: CameraSession,
    val settings: CameraSettings,
) : ViewModel() {
    val analysisExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, "vision-analysis").apply { isDaemon = true } }

    override fun onCleared() {
        analysisExecutor.shutdown()
    }
}

/**
 * Front-camera preview + analysis + still capture, bound to the current lifecycle.
 *
 * - Preview, ImageAnalysis (RGBA_8888, ~640x480, KEEP_ONLY_LATEST) and ImageCapture (MAXIMIZE_QUALITY) all use 4:3.
 * - The PreviewView uses FIT_CENTER by default ([fillCrop] = false) so the whole frame (the whole body) is always
 *   visible; overlay code maps normalized display coordinates with `DisplayMapping(..., fill = fillCrop)` using the
 *   overlay's own pixel size (the overlay must have exactly the same bounds as this composable).
 * - Frames are delivered to [VisionEngine] (which also implements VisionSource); stills via [StillCapturer].
 * - Camera permission must already be granted. Bind failures are reported through [onBindFailed].
 */
@Composable
fun CameraPreviewHost(
    modifier: Modifier = Modifier,
    fillCrop: Boolean = false,
    onBindFailed: (Throwable) -> Unit = {},
) {
    val vm: CameraHostViewModel = hiltViewModel()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val configuration = LocalConfiguration.current // changes on rotation -> rebind with new target rotation
    val useFront by vm.settings.useFront.collectAsState()

    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = if (fillCrop) PreviewView.ScaleType.FILL_CENTER else PreviewView.ScaleType.FIT_CENTER
        }
    }
    previewView.scaleType = if (fillCrop) PreviewView.ScaleType.FILL_CENTER else PreviewView.ScaleType.FIT_CENTER

    // Release ML objects when the app goes to the background; the engine restarts lazily with the next frame.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { vm.vision.stop() }

    val holder = remember { arrayOfNulls<Any>(4) } // provider, preview, analysis, capture
    val hostId = remember { vm.session.registerHost() }
    DisposableEffect(Unit) {
        onDispose {
            val p = holder[0] as? ProcessCameraProvider
            runCatching {
                (holder[2] as? ImageAnalysis)?.clearAnalyzer()
                val cases = listOfNotNull(holder[1] as? Preview, holder[2] as? ImageAnalysis, holder[3] as? ImageCapture)
                if (p != null && cases.isNotEmpty()) p.unbind(*cases.toTypedArray())
            }
            if (vm.session.imageCapture === holder[3]) vm.session.imageCapture = null
            if (vm.session.activeHost == hostId) vm.vision.stop()   // a newer host (next screen) keeps the engine running
        }
    }

    LaunchedEffect(lifecycleOwner, configuration, useFront) {
        try {
            val provider = awaitProvider(context)
            val rotation = previewView.display?.rotation ?: Surface.ROTATION_0
            // drop previous use cases of this host (rebind after rotation)
            (holder[2] as? ImageAnalysis)?.clearAnalyzer()
            val old = listOfNotNull(holder[1] as? Preview, holder[2] as? ImageAnalysis, holder[3] as? ImageCapture)
            if (old.isNotEmpty()) provider.unbind(*old.toTypedArray())

            val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
                .setTargetRotation(rotation)
                .build()
                .also { it.surfaceProvider = previewView.surfaceProvider }
            val cfg = ScanConfig()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(ratio)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(cfg.analysisWidth, cfg.analysisHeight),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            )
                        )
                        .build()
                )
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setTargetRotation(rotation)
                .build()
                .also { it.setAnalyzer(vm.analysisExecutor, vm.vision.analyzer) }
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
                .setTargetRotation(rotation)
                .build()

            val wantFront = useFront
            val front = CameraSelector.DEFAULT_FRONT_CAMERA
            val back = CameraSelector.DEFAULT_BACK_CAMERA
            val selector = when {
                wantFront && provider.hasCamera(front) -> front
                !wantFront && provider.hasCamera(back) -> back
                provider.hasCamera(front) -> front
                else -> back
            }
            // Release everything first: during a screen change the previous host may still hold its own use cases, and
            // two full sets cannot be bound to one camera at once (that left the Scan screen black with no frames).
            provider.unbindAll()
            var boundCapture: ImageCapture? = capture
            try {
                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis, capture)
            } catch (e: Exception) {
                Log.w(TAG, "bind with ImageCapture failed, retrying without it", e)
                boundCapture = null
                provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
            }
            holder[0] = provider; holder[1] = preview; holder[2] = analysis; holder[3] = boundCapture
            vm.session.imageCapture = boundCapture
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(TAG, "camera bind failed", e)
            onBindFailed(e)
        }
    }

    AndroidView(factory = { previewView }, modifier = modifier)
}

private suspend fun awaitProvider(context: android.content.Context): ProcessCameraProvider =
    suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                cont.resume(future.get())
            } catch (e: Throwable) {
                cont.resumeWithException(e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

private const val TAG = "CameraPreviewHost"
