package com.p2m.bodyscan.avatar

import android.util.Log
import dev.romainguy.kotlin.math.Float3
import dev.romainguy.kotlin.math.Quaternion
import io.github.sceneview.node.Node

/** A built avatar: skeleton of nodes with mesh children. Owns its Filament resources. */
class AvatarModel(
    val root: Node,
    val layout: AvatarLayout,
    val faceRoute: FaceRoute,
    private val resources: ModelResources,
) {
    /** Rotation about the vertical axis in degrees (turntable). */
    fun setYaw(deg: Float) {
        root.quaternion = Quaternion(0f, kotlin.math.sin(Math.toRadians(deg.toDouble() / 2.0)).toFloat(), 0f,
            kotlin.math.cos(Math.toRadians(deg.toDouble() / 2.0)).toFloat())
    }

    fun destroy() = resources.destroy()
}

/** Stage A procedural mannequin: builds the node skeleton and one coloured renderable per body part. */
object AvatarBuilder {
    private const val TAG = "AvatarBuilder"

    fun build(res: ModelResources, plan: AvatarPlan): AvatarModel {
        val layout = plan.layout
        val palette = plan.params.colors
        val nodes = HashMap<String, Node>()
        for (j in layout.joints) {
            val node = res.plainNode(j.name)
            if (j.parent != null) {
                val parentWorld = layout.worldOf(j.parent)
                node.position = Float3(j.world.x - parentWorld.x, j.world.y - parentWorld.y, j.world.z - parentWorld.z)
                nodes.getValue(j.parent).addChildNode(node)
            }
            val q = j.pose
            if (q != Quat.IDENTITY) node.quaternion = Quaternion(q.x, q.y, q.z, q.w)
            nodes[j.name] = node
        }

        val photoMi by lazy {
            plan.body?.let { b ->
                val tex = res.argbTexture(b.argb, b.width, b.height, mipmaps = true)
                res.track(res.materialLoader.createTextureInstance(tex, true, 0f, 0.9f, 0.15f))
            }
        }
        // One material instance per tint, shared by all parts of that tint.
        val materials = HashMap<PartMaterial, com.google.android.filament.MaterialInstance>()
        for (part in plan.parts) {
            try {
                val mi = if (part.material == PartMaterial.PHOTO) photoMi!! else materials.getOrPut(part.material) {
                    res.colorInstance(AvatarColors.colorOf(part.material, palette), AvatarColors.roughnessOf(part.material))
                }
                nodes.getValue(part.joint).addChildNode(res.meshNode(part.mesh, mi, part.id))
            } catch (t: Throwable) {
                // A bad part must never take the whole avatar (or the app) down.
                Log.w(TAG, "part ${part.id} failed", t)
            }
        }

        plan.human?.let { h ->
            try {
                val mi = if (h.textureArgb != null) {
                    val tex = res.argbTexture(h.textureArgb, h.textureSize, h.textureSize, mipmaps = true)
                    res.track(res.materialLoader.createTextureInstance(tex, true, 0f, 0.72f, 0.28f))
                } else res.colorInstance(plan.params.colors.skin, 0.58f, 0f, 0.3f)
                nodes.getValue("root").addChildNode(res.meshNode(h.mesh, mi, "human"))
                // Hair volume: same material/UVs as the scalp, so it shows the person's own hair texture. Never fatal.
                h.hairMesh?.let { hm ->
                    try { nodes.getValue("root").addChildNode(res.meshNode(hm, mi, "hair")) } catch (t: Throwable) { Log.w(TAG, "hair shell failed", t) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "human mesh failed", t)
            }
            return AvatarModel(nodes.getValue("root"), layout, FaceRoute.GENERIC, res)
        }

        val route = try {
            FaceRenderer.attach(res, nodes.getValue("head"), plan, palette)
        } catch (t: Throwable) {
            Log.w(TAG, "face failed", t)
            FaceRoute.GENERIC
        }
        return AvatarModel(nodes.getValue("root"), layout, route, res)
    }
}
