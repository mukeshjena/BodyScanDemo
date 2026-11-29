package com.p2m.bodyscan.avatar

import android.util.Log
import androidx.compose.ui.graphics.toArgb
import com.google.android.filament.Material
import com.google.android.filament.TextureSampler
import com.p2m.bodyscan.ui.theme.DesignTokens
import io.github.sceneview.node.Node
import kotlin.math.sqrt

/** Static viewer decoration: floor disc, accent rim, soft blob shadow and a camera-facing gradient backdrop. */
class Stage(val nodes: List<Node>, val backdrop: Node?)

object StageBuilder {
    private const val TAG = "StageBuilder"
    const val FLOOR_RADIUS = 0.85f

    /** Vertical gradient texture, row 0 = top (DesignTokens.ViewerGradientTop -> ViewerGradientBottom). */
    fun gradientPixels(width: Int, height: Int, top: Int, bottom: Int): IntArray {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            val c = AvatarColors.mix(top, bottom, y / (height - 1f))
            for (x in 0 until width) px[y * width + x] = c
        }
        return px
    }

    /** Black radial falloff, opaque in the middle, used as a fake contact shadow. */
    fun blobPixels(size: Int, maxAlpha: Float = 0.55f): IntArray {
        val px = IntArray(size * size)
        val c = (size - 1) / 2f
        for (y in 0 until size) for (x in 0 until size) {
            val dx = (x - c) / c; val dy = (y - c) / c
            val r = sqrt(dx * dx + dy * dy).coerceIn(0f, 1f)
            val s = 1f - r
            val a = (maxAlpha * s * s * (3f - 2f * s) * 255f).toInt().coerceIn(0, 255)
            px[y * size + x] = a shl 24
        }
        return px
    }

    fun build(res: ModelResources): Stage {
        val nodes = ArrayList<Node>()
        var backdrop: Node? = null
        try {
            val floorColor = DesignTokens.StageFloor.toArgb()
            val floorMi = res.colorInstance(floorColor, roughness = 0.88f, reflectance = 0.18f)
            nodes += res.meshNode(Flat.disc(FLOOR_RADIUS, -0.004f, 80), floorMi, "floor")

            val rimMi = res.colorInstance(DesignTokens.StageRim.toArgb(), roughness = 0.78f, reflectance = 0.14f)
            nodes += res.meshNode(Flat.annulus(FLOOR_RADIUS - 0.008f, FLOOR_RADIUS, -0.002f, 80), rimMi, "floorRim")
        } catch (t: Throwable) {
            Log.w(TAG, "floor failed", t)
        }
        try {
            val blob = res.argbTexture(blobPixels(128, maxAlpha = 0.62f), 128, 128, mipmaps = true)
            val blobMi = res.track(res.materialLoader.createTextureInstance(blob, false, 0f, 1f, 0f))
            nodes += res.meshNode(Flat.disc(0.54f, 0.0005f, 48), blobMi, "blobShadow")
        } catch (t: Throwable) {
            Log.w(TAG, "blob shadow failed", t)
        }
        try {
            val tex = res.argbTexture(
                gradientPixels(4, 256, DesignTokens.ViewerGradientTop.toArgb(), DesignTokens.ViewerGradientBottom.toArgb()),
                4, 256, mipmaps = false,
            )
            val sampler = TextureSampler(
                TextureSampler.MinFilter.LINEAR, TextureSampler.MagFilter.LINEAR, TextureSampler.WrapMode.CLAMP_TO_EDGE,
            )
            val mi = res.track(res.materialLoader.createImageInstance(tex, sampler))
            mi.setCullingMode(Material.CullingMode.NONE)
            val quad = res.meshNode(Flat.quadXY(1f, 1f), mi, "backdrop")
            backdrop = quad
            nodes += quad
        } catch (t: Throwable) {
            // Without the backdrop the neutral skybox of the environment shows instead.
            Log.w(TAG, "backdrop failed", t)
        }
        return Stage(nodes, backdrop)
    }
}
