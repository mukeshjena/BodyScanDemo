package com.p2m.bodyscan.avatar

/**
 * Everything needed to build the avatar in Filament, computed with pure Kotlin (safe to run on a background thread).
 * [faceMesh] is the textured face mesh fitted to the skull in the head-joint frame (null: generic face is used).
 */
class AvatarPlan(
    val params: AvatarParams,
    val layout: AvatarLayout,
    val parts: List<AvatarPart>,
    val genericFaceParts: List<AvatarPart>,
    val faceMesh: MeshData?,
    val faceTexture: FaceAsset?,
    val body: BodyTexture? = null,
    /** Fitted MakeHuman-based body (replaces [parts] when present). */
    val human: com.p2m.bodyscan.human.FittedHuman? = null,
)

object AvatarPlanner {
    fun plan(input: AvatarParams): AvatarPlan {
        // With a real face, the neck/arms/hands take the face's own skin tone so head and body match.
        val params = input.face?.let { f -> FaceSkin.estimate(f)?.let { input.copy(colors = input.colors.copy(skin = it)) } } ?: input
        val m = com.p2m.bodyscan.measure.BodyMeasurements(
            params.heightCm, params.weightKg, params.shoulderWidthCm, params.chestCm, params.waistCm, params.hipCm,
            params.thighCm, params.legLengthCm, params.torsoLengthCm, params.armLengthCm, 1f,
        )
        val human = com.p2m.bodyscan.human.HumanAvatar.fit(m, params.gender, params.body, params.face, params.colors.skin, params.colors.shoes ?: 0, params.torso)
        val layout = AvatarGeometry.layout(if (params.body != null) params else params.copy(headProfile = null))
        if (human != null) return AvatarPlan(params, layout, emptyList(), emptyList(), null, null, params.body, human)
        val body = params.body
        var parts = AvatarGeometry.parts(layout, if (body != null) params.colors.copy(shirt = null, tie = null) else params.colors)
        if (body != null) parts = BodyProjection.apply(layout, parts, body, hasFace = params.face != null)
        val head = layout.worldOf("head")
        val centreInJoint = V3(layout.headCenter.x - head.x, layout.headCenter.y - head.y, layout.headCenter.z - head.z)
        val generic = if (body != null) emptyList() else GenericFace.parts(layout.head, centreInJoint)

        var faceMesh: MeshData? = null
        var faceAsset: FaceAsset? = null
        val face = params.face
        if (face != null && body?.head == null) {   // with a painted head tile the face is part of the body texture
            val fit = try {
                FaceFit.fit(
                    face.meshVertices, face.meshUvs, face.meshIndices, layout.head,
                    centerY = -0.04f * layout.head.ry * 2f,
                )
            } catch (_: Throwable) {
                null
            }
            if (fit != null && face.textureSize > 0 && face.textureArgb.size >= face.textureSize * face.textureSize) {
                // FaceAsset uv: v measured from the top row; Filament samples v = 0 at the first uploaded row on screen-bottom.
                val uvFlipped = FloatArray(fit.uvs.size) { if (it % 2 == 1) 1f - fit.uvs[it] else fit.uvs[it] }
                faceMesh = MeshData(fit.positions, fit.normals, fit.indices, uvFlipped)
                    .translated(centreInJoint.x, centreInJoint.y, centreInJoint.z)
                faceAsset = face
            }
        }
        return AvatarPlan(params, layout, parts, generic, faceMesh, faceAsset, body)
    }
}

/** Median colour of forehead + under-eye cheek samples of the face texture (beard and hair mostly excluded). */
object FaceSkin {
    private val BOXES = listOf(
        floatArrayOf(0.34f, 0.60f, 0.20f, 0.27f),   // forehead  (u0, u1, v0, v1; v from the top)
        floatArrayOf(0.22f, 0.40f, 0.42f, 0.50f),   // cheek A
        floatArrayOf(0.60f, 0.78f, 0.42f, 0.50f),   // cheek B
    )

    fun estimate(face: FaceAsset): Int? {
        val n = face.textureSize
        if (n <= 0 || face.textureArgb.size < n * n) return null
        val r = ArrayList<Int>(); val g = ArrayList<Int>(); val b = ArrayList<Int>()
        for (box in BOXES) {
            for (y in (box[2] * n).toInt() until (box[3] * n).toInt()) for (x in (box[0] * n).toInt() until (box[1] * n).toInt()) {
                val c = face.textureArgb[y * n + x]
                if ((c ushr 24) < 240) continue
                r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
            }
        }
        if (r.size < 50) return null
        fun med(l: MutableList<Int>): Int { l.sort(); return l[l.size / 2] }
        return (0xFF shl 24) or (med(r) shl 16) or (med(g) shl 8) or med(b)
    }
}
