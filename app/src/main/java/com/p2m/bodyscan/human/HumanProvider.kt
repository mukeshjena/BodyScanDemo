package com.p2m.bodyscan.human

import android.content.res.AssetManager
import android.util.Log
import com.p2m.bodyscan.avatar.MeshData
import com.p2m.bodyscan.measure.BodyMeasurements

/** Process-wide holder of the (7 MB) human model assets; loaded lazily once, null if unavailable (mannequin fallback). */
object HumanProvider {
    private const val TAG = "HumanProvider"
    @Volatile private var assetManager: AssetManager? = null
    @Volatile private var cached: HumanBody? = null
    @Volatile private var failed = false

    fun init(am: AssetManager) { assetManager = am }

    /** For JVM tests and tools. */
    fun install(body: HumanBody) { cached = body }

    @Synchronized
    fun body(): HumanBody? {
        cached?.let { return it }
        if (failed) return null
        val am = assetManager ?: return null
        return try {
            am.open("human/human_mesh.bin").use { m -> am.open("human/human_targets.bin").use { t -> HumanBody(HumanAssets.load(m, t)) } }
                .also { cached = it }
        } catch (t: Throwable) {
            Log.e(TAG, "human assets failed to load", t); failed = true; null
        }
    }
}

/** A fitted body ready for rendering. [textureArgb] is size*size opaque ARGB (row 0 = top) or null for a plain skin body. */
class FittedHuman(
    val mesh: MeshData, val params: HumanParams, val report: FitReport,
    val textureArgb: IntArray? = null, val textureSize: Int = 0,
    /** Hair-volume shell over the scalp (shares the body UVs/texture); null = plain scalp. */
    val hairMesh: MeshData? = null,
)

object HumanAvatar {
    private const val MIN_PROJECTED_FACE_PX = 145f

    /** Similarity (avatar xy -> canonical face xy) from eyes + mouth, and the painted head tile of the atlas. */
    internal fun faceProjection(body: HumanBody, rest: FloatArray, tex: com.p2m.bodyscan.avatar.BodyTexture?, face: com.p2m.bodyscan.avatar.FaceAsset?): FaceProjection? {
        val tile = tex?.head ?: return null
        // A face cropped from a distant full-body photo is no sharper than the FRONT photo itself (and already aligned with
        // its hair/glasses): projecting it only adds a mask halo. Only real close-ups (or unknown width = 0) are projected.
        if (face != null && face.sourceFaceWidthPx > 0f && face.sourceFaceWidthPx < MIN_PROJECTED_FACE_PX) return null
        val v = face?.meshVertices ?: return null
        if (v.size < 3 * 468) return null
        fun c(i: Int) = floatArrayOf(v[3 * i], v[3 * i + 1])
        fun mid(a: Int, b: Int) = c(a).let { x -> c(b).let { y -> floatArrayOf((x[0] + y[0]) / 2f, (x[1] + y[1]) / 2f) } }
        val canon = listOf(mid(263, 362), mid(33, 133), mid(61, 291), c(152))     // left eye, right eye, mouth centre, chin tip
        val eL = HumanPoser.headOf(body, rest, "eye.L") ?: return null
        val eR = HumanPoser.headOf(body, rest, "eye.R") ?: return null
        val o1 = HumanPoser.headOf(body, rest, "oris01") ?: return null
        val o5 = HumanPoser.headOf(body, rest, "oris05") ?: return null
        val chin = HumanPoser.tailOf(body, rest, "jaw") ?: return null
        // eye.L / eye.R are the avatar's own left/right; +x = person's left, matching the canonical frame
        val avatar = listOf(eL, eR, floatArrayOf(0f, (o1[1] + o5[1]) / 2f, 0f), chin)
        val n = 4
        val amx = avatar.map { it[0] }.average().toFloat(); val amy = avatar.map { it[1] }.average().toFloat()
        val bmx = canon.map { it[0] }.average().toFloat(); val bmy = canon.map { it[1] }.average().toFloat()
        var dot = 0f; var cross = 0f; var norm = 0f
        for (i in 0 until n) {
            val ax = avatar[i][0] - amx; val ay = avatar[i][1] - amy
            val bx = canon[i][0] - bmx; val by = canon[i][1] - bmy
            dot += ax * bx + ay * by; cross += ax * by - ay * bx; norm += ax * ax + ay * ay
        }
        if (norm < 1e-9f) return null
        val kc = dot / norm; val ks = cross / norm
        val tx = bmx - (kc * amx - ks * amy); val ty = bmy - (ks * amx + kc * amy)
        val neckY = chin[1] - 0.02f   // just below the chin tip, so the whole chin/beard gets the sharp face
        return FaceProjection(
            tex.argb, tex.width, tile.tileX.toInt(), tile.tileY.toInt(), tile.w.toInt(), tile.h.toInt(),
            tile.cx0, tile.cx1, tile.cy0, tile.cy1, floatArrayOf(kc, -ks, tx, ks, kc, ty), neckY,
        )
    }

    /** Hair-volume shell from the head frame + photos; null on any problem (plain scalp then). */
    internal fun hairShell(
        body: HumanBody, rest: FloatArray, pos: FloatArray, nrm: FloatArray, uv: FloatArray,
        views: PhotoViews?, frontHairlineDy: Float = 0.056f, backHairDropM: Float = 0f,
    ): MeshData? = try {
        val eL = HumanPoser.headOf(body, rest, "eye.L")!!; val eR = HumanPoser.headOf(body, rest, "eye.R")!!
        val hb = HumanPoser.headOf(body, rest, "head")!!
        var top = 0f
        for (i in 0 until body.vertexCount) top = maxOf(top, pos[i * 3 + 1])
        val head = HumanHair.Head(
            eyeY = (eL[1] + eR[1]) / 2f, eyeZ = (eL[2] + eR[2]) / 2f,
            centreX = (eL[0] + eR[0]) / 2f, centreZ = ((eL[2] + eR[2]) / 2f + hb[2]) / 2f, topY = top,
        )
        val vol = HumanHair.estimate(views, head, pos, body.vertexCount)
        Log.i("HumanAvatar", "hair volume top=${vol.top} side=${vol.side} back=${vol.back} hairline=$frontHairlineDy drop=$backHairDropM")
        HumanHair.build(pos, nrm, uv, body.indices, head, vol, frontHairlineDy = frontHairlineDy, backHairDropM = backHairDropM)
    } catch (t: Throwable) {
        Log.w("HumanAvatar", "hair shell failed", t); null
    }

    /** Arm upper/forearm angles from vertical (degrees) in the front photo: (upperL, upperR, foreL, foreR). */
    internal fun armAngles(v: PhotoView): FloatArray {
        fun ang(a: Int, b: Int): Float {
            val dx = kotlin.math.abs(v.lx[b] - v.lx[a]); val dy = v.ly[b] - v.ly[a]
            return Math.toDegrees(kotlin.math.atan2(dx.toDouble(), kotlin.math.max(dy, 1f).toDouble())).toFloat().coerceIn(4f, 55f)
        }
        return floatArrayOf(ang(11, 13), ang(12, 14), ang(13, 15), ang(14, 16))
    }

    /** Leg angles from vertical (degrees) in the front photo: person-left, person-right. */
    internal fun legAngles(v: PhotoView): Pair<Float, Float> {
        fun ang(h: Int, a: Int): Float {
            val dx = kotlin.math.abs(v.lx[a] - v.lx[h]); val dy = v.ly[a] - v.ly[h]
            return Math.toDegrees(kotlin.math.atan2(dx.toDouble(), kotlin.math.max(dy, 10f).toDouble())).toFloat().coerceIn(1.5f, 6.5f)
        }
        return ang(23, 27) to ang(24, 28)
    }

    /** Fits the MakeHuman-based body to [m]. Returns null if the model is unavailable or anything goes wrong. */
    /** Optional debug hook (set in debug builds): receives the baked texture so it can be inspected off-device. */
    @Volatile var textureDump: ((IntArray, Int) -> Unit)? = null

    fun fit(
        m: BodyMeasurements,
        gender: Float,
        bodyTex: com.p2m.bodyscan.avatar.BodyTexture? = null,
        face: com.p2m.bodyscan.avatar.FaceAsset? = null,
        skin: Int = 0xFFD9A98A.toInt(),
        shoe: Int = 0,
        torso: com.p2m.bodyscan.measure.TorsoProfile? = null,
    ): FittedHuman? {
        val views = bodyTex?.views
        val body = HumanProvider.body() ?: return null
        return try {
            val (params, report) = HumanFitter.fit(body, m, gender, torso = torso)
            Log.i("HumanAvatar", "fit $report bulk=${params.bulk} weightParam=${params.weight}")
            val rest = body.evaluate(params)
            // centre on the vertical axis (x/z bounding-box centre of the T-pose body, anchors included)
            val nV = body.vertexCount
            var zmin = Float.MAX_VALUE; var zmax = -Float.MAX_VALUE; var xmin = Float.MAX_VALUE; var xmax = -Float.MAX_VALUE
            for (i in 0 until nV) { zmin = minOf(zmin, rest[i * 3 + 2]); zmax = maxOf(zmax, rest[i * 3 + 2]); xmin = minOf(xmin, rest[i * 3]); xmax = maxOf(xmax, rest[i * 3]) }
            val cx = (xmin + xmax) / 2f; val cz = (zmin + zmax) / 2f
            for (i in 0 until rest.size / 3) { rest[i * 3] -= cx; rest[i * 3 + 2] -= cz }
            if (views != null) body.smoothClothedAnatomy(rest, wrapShoes = shoe != 0)
            body.refineFacialSockets(rest)
            // arms & legs match the person's standing posture in the front photo (default: relaxed 11 deg arms, 2.5 deg legs)
            val arms = views?.front?.let { armAngles(it) } ?: floatArrayOf(11f, 11f, 11f, 11f)
            val (legL, legR) = views?.front?.let { legAngles(it) } ?: (2.5f to 2.5f)
            val posed = HumanPosing.armsDown(body, rest, arms[0], arms[1], arms[2], arms[3], legL, legR)
            if (views != null && shoe != 0) body.wrapShoesLast(posed)
            val nrm = body.normals(posed)
            val pos = posed.copyOf(nV * 3)
            // OBJ v is up (v = 1 at the top of the image) and Filament uses the same orientation: no flip.
            val uv = body.uvs.copyOf()
            var tex: IntArray? = null
            var hairlineDy = 0.056f
            var backHairDrop = 0f
            if (views != null) {
                val t0 = System.currentTimeMillis()
                tex = try {
                    fun y(bone: String) = HumanPoser.headOf(body, posed, bone)!![1]
                    var top = 0f
                    for (i in 0 until nV) top = maxOf(top, pos[i * 3 + 1])
                    val lm = AvatarLandmarks(
                        0f, (y("foot.L") + y("foot.R")) / 2f, (y("lowerleg01.L") + y("lowerleg01.R")) / 2f,
                        (y("upperleg01.L") + y("upperleg01.R")) / 2f, (y("upperarm01.L") + y("upperarm01.R")) / 2f, top,
                        eyeY = (y("eye.L") + y("eye.R")) / 2f, mouthY = (y("oris01") + y("oris05")) / 2f,
                    )
                    hairlineDy = HumanTextureBaker.estimateFrontHairlineDy(views.front, lm, skin)
                    backHairDrop = if (gender < 0.5f) HumanTextureBaker.estimateBackHairDrop(views, lm, skin) else 0f
                    val parts = runCatching { BodyParts.build(body, posed) }.onFailure { Log.w("HumanAvatar", "body parts failed", it) }.getOrNull()
                    HumanTextureBaker.bake(pos, nrm, body.uvs, body.indices, lm, views, skin, face = faceProjection(body, posed, bodyTex, face), shoe = shoe, handWeight = HumanTextureBaker.handWeights(body.rig, nV), parts = parts, frontHairlineDy = hairlineDy)
                } catch (t: Throwable) { Log.e("HumanAvatar", "texture bake failed", t); null }
                Log.i("HumanAvatar", "texture baked=${tex != null} in ${System.currentTimeMillis() - t0} ms, arms=${arms.joinToString("/")} legs=$legL/$legR")
                tex?.let { textureDump?.invoke(it, HumanTextureBaker.SIZE) }
            }
            val hair = hairShell(body, posed, pos, nrm, uv, views, hairlineDy, backHairDrop)
            FittedHuman(MeshData(pos, nrm, body.indices, uv), params, report, tex, if (tex != null) HumanTextureBaker.SIZE else 0, hair)
        } catch (t: Throwable) {
            Log.e("HumanAvatar", "fit failed", t); null
        }
    }
}
