package com.p2m.bodyscan.avatar

import android.util.Log
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.google.android.filament.LightManager
import com.p2m.bodyscan.R
import dev.romainguy.kotlin.math.Float3
import dev.romainguy.kotlin.math.Float4
import dev.romainguy.kotlin.math.normalize
import io.github.sceneview.Scene
import io.github.sceneview.SceneView
import io.github.sceneview.environment.Environment
import io.github.sceneview.gesture.CameraGestureDetector
import io.github.sceneview.loaders.EnvironmentLoader
import io.github.sceneview.node.CameraNode
import io.github.sceneview.node.LightNode
import io.github.sceneview.node.Node
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberEnvironment
import io.github.sceneview.rememberEnvironmentLoader
import io.github.sceneview.rememberMainLightNode
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberNodes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.max

private const val TAG = "AvatarViewer"
private const val BACKDROP_DISTANCE = 40f
private const val RETIRE_FRAMES = 4

/** Mutable interaction + scene state shared by gestures (main thread) and the frame callback (main thread). */
/** Debug builds only: `adb shell setprop debug.bodyscan.cam "yaw,pitch,zoom,targetFraction"` frames the avatar for close-ups. */
private fun readDebugCam(): FloatArray? {
    if (!com.p2m.bodyscan.BuildConfig.DEBUG) return null
    return try {
        val out = Runtime.getRuntime().exec(arrayOf("getprop", "debug.bodyscan.cam")).inputStream.bufferedReader().readText().trim()
        out.split(",").map { it.trim().toFloat() }.takeIf { it.size == 4 }?.toFloatArray()
    } catch (_: Throwable) { null }
}

private class ViewerState {
    var debugCam: FloatArray? = readDebugCam()
    var yaw = debugCam?.get(0) ?: CameraRig.DEFAULT_YAW
    var pitch = debugCam?.get(1) ?: CameraRig.DEFAULT_PITCH
    var zoom = debugCam?.get(2) ?: CameraRig.DEFAULT_ZOOM
    var lastTouchNs = System.nanoTime()
    var lastFrameNs = 0L
    var model: AvatarModel? = null
    var backdrop: Node? = null
    var stageNodes: List<Node> = emptyList()
    var sceneView: SceneView? = null
    var disposed = false
    val retired = ArrayList<Pair<AvatarModel, Int>>()

    fun touch() { lastTouchNs = System.nanoTime() }

    fun reset() {
        debugCam = readDebugCam()
        yaw = debugCam?.get(0) ?: CameraRig.DEFAULT_YAW; pitch = debugCam?.get(1) ?: CameraRig.DEFAULT_PITCH; zoom = debugCam?.get(2) ?: CameraRig.DEFAULT_ZOOM
        touch()
    }

    fun retire(m: AvatarModel) {
        try { sceneView?.removeChildNode(m.root) } catch (t: Throwable) { Log.w(TAG, "remove failed", t) }
        retired.add(m to RETIRE_FRAMES)
    }

    /** Called every rendered frame. */
    fun onFrame(frameNs: Long, camera: CameraNode, autoRotate: Boolean) {
        if (disposed) return
        val dt = if (lastFrameNs == 0L) 0f else ((frameNs - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNs = frameNs

        val idle = (System.nanoTime() - lastTouchNs) / 1e9f
        if (debugCam == null && autoRotate && CameraRig.spinActive(idle)) {
            yaw = CameraRig.wrapDegrees(yaw + CameraRig.SPIN_DEG_PER_S * CameraRig.spinFactor(idle) * dt)
        }
        val m = model
        m?.setYaw(yaw)

        // Projection scale terms (1 / tan(half fov)); fall back to a 28 mm lens when not available yet.
        var p11 = 28f / 12f
        var p00 = p11 / 0.6f
        try {
            val proj = camera.projectionTransform
            val a = abs(proj.y.y); val b = abs(proj.x.x)
            if (a > 0.2f && a < 50f) p11 = a
            if (b > 0.2f && b < 50f) p00 = b
        } catch (_: Throwable) { /* keep fallback */ }

        val h = m?.layout?.heightM ?: 1.7f
        val dist = CameraRig.fittedDistance(h, p11, p00) * (if (debugCam != null) zoom else CameraRig.clampZoom(zoom))
        val target = debugCam?.let { V3(0f, h * it[3], 0f) } ?: CameraRig.target(h)
        val eye = CameraRig.eye(target, dist, CameraRig.clampPitch(pitch))
        camera.position = Float3(eye.x, eye.y, eye.z)
        camera.lookAt(Float3(target.x, target.y, target.z))

        backdrop?.let { bd ->
            val fwd = normalize(Float3(target.x - eye.x, target.y - eye.y, target.z - eye.z))
            val pos = Float3(eye.x, eye.y, eye.z) + fwd * BACKDROP_DISTANCE
            bd.position = pos
            bd.quaternion = camera.worldQuaternion
            val vh = 2f * BACKDROP_DISTANCE / max(p11, 0.2f) * 1.05f
            bd.scale = Float3(vh * 4f, vh, 1f)
        }

        if (retired.isNotEmpty()) {
            val it = retired.listIterator()
            while (it.hasNext()) {
                val (model, left) = it.next()
                if (left <= 1) { model.destroy(); it.remove() } else it.set(model to left - 1)
            }
        }
    }
}

private fun createEnvironment(loader: EnvironmentLoader): Environment = try {
    loader.createKTX1Environment("environments/neutral/neutral_ibl.ktx", "environments/neutral/neutral_skybox.ktx")
        .also { it.indirectLight?.intensity = 38_000f }
} catch (t: Throwable) {
    Log.w(TAG, "IBL environment failed, using an empty one", t)
    Environment()
}

/**
 * 3D avatar viewer: studio gradient backdrop, key + fill + rim lights and IBL, floor disc with blob shadow,
 * one-finger orbit, pinch zoom (clamped), double-tap reset, idle auto-rotate. The model is rebuilt (debounced) when
 * [params] change. All Filament objects are destroyed when the composable leaves the composition.
 */
@Composable
fun AvatarViewer(
    params: AvatarParams,
    modifier: Modifier = Modifier,
    autoRotate: Boolean = true,
    rebuildDebounceMs: Long = 140L,
    onFaceRoute: (FaceRoute) -> Unit = {},
    onReady: (Boolean) -> Unit = {},
) {
    val engine = rememberEngine()
    val materialLoader = rememberMaterialLoader(engine)
    val environmentLoader = rememberEnvironmentLoader(engine)
    val environment = rememberEnvironment(environmentLoader) { createEnvironment(environmentLoader) }
    val cameraNode = rememberCameraNode(engine) { position = Float3(0f, 0.9f, 3.5f) }
    val mainLight = rememberMainLightNode(engine) {
        intensity = 78_000f
        color = Float4(1f, 0.97f, 0.93f, 1f)
        isShadowCaster = false
        lightDirection = normalize(Float3(-0.38f, -0.32f, -0.87f))
    }
    val childNodes = rememberNodes()
    val state = remember { ViewerState() }
    val stageRes = remember(engine, materialLoader) { ModelResources(engine, materialLoader) }
    val currentAutoRotate by rememberUpdatedState(autoRotate)
    val currentOnFaceRoute by rememberUpdatedState(onFaceRoute)
    val currentOnReady by rememberUpdatedState(onReady)

    // Static stage: floor, rim, blob shadow, backdrop, fill and rim lights.
    LaunchedEffect(stageRes) {
        try {
            val stage = StageBuilder.build(stageRes)
            state.backdrop = stage.backdrop
            state.stageNodes = stage.nodes
            childNodes.addAll(stage.nodes)
        } catch (t: Throwable) {
            Log.w(TAG, "stage failed", t)
        }
        try {
            val fill = stageRes.track(
                LightNode(engine, LightManager.Type.DIRECTIONAL) {
                    castShadows(false)
                    color(0.86f, 0.92f, 1f)
                    intensity(28_000f)
                    direction(0.60f, -0.10f, -0.78f)
                },
            )
            val rim = stageRes.track(
                LightNode(engine, LightManager.Type.DIRECTIONAL) {
                    castShadows(false)
                    color(0.76f, 0.92f, 1f)
                    intensity(36_000f)
                    direction(-0.28f, -0.18f, 0.94f)
                },
            )
            childNodes.add(fill)
            childNodes.add(rim)
            state.stageNodes = state.stageNodes + fill + rim
        } catch (t: Throwable) {
            Log.w(TAG, "extra lights failed", t)
        }
    }

    // Avatar (re)build when params change; the first build is immediate, later ones are debounced for sliders.
    LaunchedEffect(params) {
        currentOnReady(false)
        if (state.model != null) delay(rebuildDebounceMs)
        val plan = withContext(Dispatchers.Default) { AvatarPlanner.plan(params) }
        val res = ModelResources(engine, materialLoader)
        try {
            val model = AvatarBuilder.build(res, plan)
            val old = state.model
            state.model = model
            model.setYaw(state.yaw)
            childNodes.add(model.root)
            if (old != null) {
                childNodes.remove(old.root)
                state.retire(old)
            }
            currentOnReady(true)
            currentOnFaceRoute(model.faceRoute)
        } catch (t: Throwable) {
            Log.e(TAG, "avatar build failed", t)
            res.destroy()
            currentOnReady(true)
        }
    }

    val description = stringResource(R.string.res_viewer_description)
    Box(modifier.semantics { contentDescription = description }) {
        Scene(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            materialLoader = materialLoader,
            environmentLoader = environmentLoader,
            environment = environment,
            mainLightNode = mainLight,
            cameraNode = cameraNode,
            childNodes = childNodes,
            cameraManipulator = null as CameraGestureDetector.CameraManipulator?,
            onFrame = { ns -> state.onFrame(ns, cameraNode, currentAutoRotate) },
            onViewCreated = {
                state.sceneView = this
                try {
                    val msaa = view.multiSampleAntiAliasingOptions
                    msaa.enabled = true
                    view.multiSampleAntiAliasingOptions = msaa
                } catch (t: Throwable) {
                    Log.w(TAG, "MSAA unavailable", t)
                }
            },
        )
        // Transparent gesture layer on top of the SurfaceView (the Scene itself gets no touches).
        Box(
            Modifier
                .matchParentSize()
                .pointerInput(Unit) { detectTapGestures(onDoubleTap = { state.reset() }) }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        state.touch()
                        state.yaw = CameraRig.wrapDegrees(state.yaw + pan.x * CameraRig.DEG_PER_PIXEL)
                        state.pitch = CameraRig.clampPitch(state.pitch + pan.y * CameraRig.PITCH_DEG_PER_PIXEL)
                        if (zoom > 0f && zoom != 1f) state.zoom = CameraRig.clampZoom(state.zoom / zoom)
                    }
                },
        )
    }

    // Declared after Scene(...) so it is disposed BEFORE the engine and SceneView are torn down.
    DisposableEffect(state, stageRes) {
        onDispose {
            state.disposed = true
            val sv = state.sceneView
            try {
                state.model?.let { m -> sv?.removeChildNode(m.root) }
                for (n in state.stageNodes) sv?.removeChildNode(n)
            } catch (t: Throwable) {
                Log.w(TAG, "scene cleanup failed", t)
            }
            state.model?.destroy(); state.model = null
            for ((m, _) in state.retired) m.destroy()
            state.retired.clear()
            stageRes.destroy()
        }
    }
}
