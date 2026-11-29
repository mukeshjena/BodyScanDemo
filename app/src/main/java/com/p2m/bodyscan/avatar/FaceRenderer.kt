package com.p2m.bodyscan.avatar

import android.util.Log
import com.google.android.filament.Material
import com.p2m.bodyscan.measure.ColorPalette
import io.github.sceneview.node.Node

/** Which way the face was drawn (reported by the viewer for diagnostics / the dev screen). */
enum class FaceRoute {
    /** Runtime mesh built from FaceAsset vertices/UVs with the face texture (SceneView transparent_textured material). */
    TEXTURED_MESH,

    /** Minimal generic face (eyes, brows, nose, mouth) because no usable FaceAsset was provided. */
    GENERIC,
}

/**
 * Attaches the face to the head node.
 *
 * Route used: a Filament runtime mesh (VertexBuffer/IndexBuffer through [ModelResources.meshNode]) fitted onto the skull
 * by [FaceFit], textured with the ARGB face texture through SceneView's own `transparent_textured` material
 * (`MaterialLoader.createTextureInstance(..., isOpaque = false)`). SceneView ships no material with a view-angle
 * uniform, so the "fade toward skin tone beyond ~60 degrees" is achieved geometrically instead: the mesh rim hugs
 * the skull (the skull occludes the stretched side pixels) and the texture alpha is feathered by the face pipeline.
 */
object FaceRenderer {
    private const val TAG = "FaceRenderer"

    fun attach(res: ModelResources, head: Node, plan: AvatarPlan, palette: ColorPalette): FaceRoute {
        val mesh = plan.faceMesh
        val asset = plan.faceTexture
        if (mesh != null && asset != null) {
            try {
                val tex = res.argbTexture(asset.textureArgb, asset.textureSize, asset.textureSize, mipmaps = true)
                val mi = res.track(
                    res.materialLoader.createTextureInstance(tex, false, 0f, 0.62f, 0.30f),
                )
                // Winding of foreign meshes is normalised by FaceFit, but never cull the face by accident.
                mi.setCullingMode(Material.CullingMode.NONE)
                val node = res.meshNode(mesh, mi, "face")
                head.addChildNode(node)
                return FaceRoute.TEXTURED_MESH
            } catch (t: Throwable) {
                Log.w(TAG, "textured face failed, using generic face", t)
            }
        }
        attachGeneric(res, head, plan, palette)
        return FaceRoute.GENERIC
    }

    fun attachGeneric(res: ModelResources, head: Node, plan: AvatarPlan, palette: ColorPalette) {
        for (p in plan.genericFaceParts) {
            try {
                val mi = res.colorInstance(AvatarColors.colorOf(p.material, palette), AvatarColors.roughnessOf(p.material))
                head.addChildNode(res.meshNode(p.mesh, mi, p.id))
            } catch (t: Throwable) {
                Log.w(TAG, "generic face part ${p.id} failed", t)
            }
        }
    }
}
