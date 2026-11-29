package com.p2m.bodyscan.camera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Holds the bound [ImageCapture] (set by [CameraPreviewHost]) and implements [StillCapturer].
 * The returned still is upright and NOT mirrored (true image, even though the preview is mirrored).
 */
@Singleton
class CameraSession @Inject constructor() : StillCapturer {

    @Volatile internal var imageCapture: ImageCapture? = null

    /** Counts camera hosts so an old host being disposed does not tear down what its replacement just started. */
    private val hostCounter = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile internal var activeHost = 0
    internal fun registerHost(): Int = hostCounter.incrementAndGet().also { activeHost = it }

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "still-capture").apply { isDaemon = true } }

    override suspend fun captureStill(): Bitmap? {
        val capture = imageCapture ?: return null
        return suspendCancellableCoroutine { cont ->
            try {
                capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val bmp = try {
                            val raw = image.toBitmap()
                            val rot = image.imageInfo.rotationDegrees
                            if (rot == 0) raw else {
                                val m = Matrix().apply { postRotate(rot.toFloat()) }
                                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true).also { if (it !== raw) raw.recycle() }
                            }
                        } catch (e: Throwable) {
                            Log.w(TAG, "still decode failed", e)
                            null
                        } finally {
                            image.close()
                        }
                        if (cont.isActive) cont.resume(bmp)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        Log.w(TAG, "still capture failed", exception)
                        if (cont.isActive) cont.resume(null)
                    }
                })
            } catch (e: Throwable) {
                Log.w(TAG, "takePicture threw", e)
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private companion object { const val TAG = "CameraSession" }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class CameraModule {
    @Binds
    @Singleton
    abstract fun bindStillCapturer(impl: CameraSession): StillCapturer
}
