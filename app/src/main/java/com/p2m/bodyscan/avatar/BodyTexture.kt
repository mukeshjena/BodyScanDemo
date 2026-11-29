package com.p2m.bodyscan.avatar

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.vision.Lm
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Image-side description of one captured photo placed in the atlas: where the body landmarks are (source pixels of
 * the upright, un-mirrored photo), how big a pixel is in metres, and where the cropped photo sits in the atlas.
 * Limb arrays hold three (x, y) points: shoulder/elbow/wrist or hip/knee/ankle of the AVATAR's left / right side.
 */
class ViewSource(
    val xSign: Float,
    val mPerPx: Float,
    val soleRow: Float, val topRow: Float,
    val ankleRow: Float, val kneeRow: Float, val hipRow: Float, val shoulderRow: Float,
    val headX: Float, val shoulderX: Float, val hipX: Float, val ankleX: Float,
    val armL: FloatArray, val armR: FloatArray, val legL: FloatArray, val legR: FloatArray,
    val cropX: Float, val cropY: Float, val scale: Float,
    val tileX: Float, val tileW: Float, val tileH: Float,
    val isSide: Boolean = false, val zSign: Float = 1f,
    /** Face-mesh canonical (x, y) -> photo pixel as [m00, m01, tx, m10, m11, ty]; set on the front photo when a face mesh exists. */
    val headMap: FloatArray? = null,
    /** Hand tile of the avatar's left/right hand: [photoCentreX, photoCentreY, photoHalfSize, atlasX, atlasY]. */
    val handL: FloatArray? = null, val handR: FloatArray? = null,
)

/**
 * The user's own photos (front on the left tile, back on the right tile) with the background bled away, plus the
 * data needed to project them onto the avatar. In memory only.
 */
class BodyTexture(
    val width: Int,
    val height: Int,
    val argb: IntArray,
    val front: ViewSource,
    val back: ViewSource?,
    val flatU: Float,
    val flatV: Float,
    val side: ViewSource? = null,
    val head: HeadTile? = null,
    /** (u, v) of 5 flat colour patches: skin, hair, top, bottom, shoes (used where a view is missing). */
    val patchUV: FloatArray = FloatArray(0),
    /** The prepared photos themselves, used to texture the MakeHuman body (null when unavailable). */
    val views: com.p2m.bodyscan.human.PhotoViews? = null,
) {
    fun clear() { argb.fill(0); views?.all?.forEach { it.px.fill(0) } }
}

/** Builds a [BodyTexture] from the best front and back frames of a scan. Pure Kotlin (JVM-testable). */
object BodyTextureFactory {
    const val ATLAS_W = 1920
    const val ATLAS_H = 1280 + 640     // two/three photo tiles on top, head tile + flat colour patch below
    private const val TILE_W = 640
    private const val TILE_H = 1280
    private const val HEAD_W = 512
    private const val HEAD_H = 640
    private const val HAND_T = 192
    private const val FILL_PASSES = 14
    private const val ERODE_PASSES = 1
    private const val FLAT = 16
    private const val MODE_FRONT = 0
    private const val MODE_BACK = 1
    private const val MODE_SIDE = 2
    private const val MOUTH_L = 9
    private const val MOUTH_R = 10

    private class Prepared(
        val w: Int, val h: Int, val px: IntArray, val lx: FloatArray, val ly: FloatArray,
        val minX: Int, val maxX: Int, val minY: Int, val maxY: Int, val mirrored: Boolean, val mean: FloatArray, val vis: FloatArray,
        val pxHand: IntArray, val noseDepth: Float, val mask: ByteArray,
    )

    fun build(frames: Map<ScanStepType, List<CapturedFrame>>, heightCm: Float, skinColor: Int, face: FaceAsset? = null, palette: com.p2m.bodyscan.measure.ColorPalette? = null): BodyTexture? {
        fun best(vararg steps: ScanStepType) = steps.flatMap { frames[it].orEmpty() }
            .filter { it.frame.pose.hasPerson && it.frame.category != null }
            .maxByOrNull { it.quality }
        val frontCf = best(ScanStepType.FRONT, ScanStepType.FRONT_FINISH) ?: return null
        val front = prepare(frontCf, null) ?: return null
        // A BACK frame that shows the face (nose and eyes clearly visible) is not a back view: never use it as one.
        val back = best(ScanStepType.BACK)?.let { prepare(it, front.mirrored) }?.takeIf { !facesCamera(it) }?.also { matchGain(it, front) }

        val atlas = IntArray(ATLAS_W * ATLAS_H) { skinColor or (0xFF shl 24) }
        val side = best(ScanStepType.SIDE)?.let { prepare(it, front.mirrored) }?.takeIf { abs(it.lx[Lm.NOSE] - (it.lx[Lm.L_HIP] + it.lx[Lm.R_HIP]) / 2f) > 0.03f * it.w }?.also { matchGain(it, front) }
        val fs = place(atlas, front, 0, heightCm, MODE_FRONT, face)
        val bs = back?.let { place(atlas, it, TILE_W, heightCm, MODE_BACK) }
        val ss = side?.let { place(atlas, it, 2 * TILE_W, heightCm, MODE_SIDE) }
        val ht = if (face != null && fs.headMap != null) paintHead(atlas, front, face, fs.headMap, palette?.hair ?: skinColor) else null
        val colors = intArrayOf(skinColor, palette?.hair ?: skinColor, palette?.top ?: skinColor, palette?.bottom ?: skinColor, palette?.shoes ?: palette?.bottom ?: skinColor)
        val patchUV = FloatArray(10)
        for ((k, c) in colors.withIndex()) {
            for (y in ATLAS_H - FLAT until ATLAS_H) for (x in ATLAS_W - FLAT * (k + 1) until ATLAS_W - FLAT * k) atlas[y * ATLAS_W + x] = c or (0xFF shl 24)
            patchUV[2 * k] = (ATLAS_W - FLAT * (k + 0.5f)) / ATLAS_W
            patchUV[2 * k + 1] = (ATLAS_H - FLAT / 2f) / ATLAS_H
        }
        return BodyTexture(
            ATLAS_W, ATLAS_H, atlas, fs, bs,
            patchUV[0], patchUV[1], ss, ht, patchUV,
            runCatching { views(frames) }.getOrNull(),
        )
    }

    /** Same frame selection as [build], but returns the prepared photos themselves (for projection onto the human body). */
    fun views(frames: Map<ScanStepType, List<CapturedFrame>>): com.p2m.bodyscan.human.PhotoViews? {
        fun best(vararg steps: ScanStepType) = steps.flatMap { frames[it].orEmpty() }
            .filter { it.frame.pose.hasPerson && it.frame.category != null }
            .maxByOrNull { it.quality }
        val frontCf = best(ScanStepType.FRONT, ScanStepType.FRONT_FINISH) ?: return null
        val front = prepare(frontCf, null) ?: return null
        val back = best(ScanStepType.BACK)?.let { prepare(it, front.mirrored) }?.takeIf { !facesCamera(it) }?.also { matchGain(it, front) }
        val side = best(ScanStepType.SIDE)?.let { prepare(it, front.mirrored) }?.takeIf { abs(it.lx[Lm.NOSE] - (it.lx[Lm.L_HIP] + it.lx[Lm.R_HIP]) / 2f) > 0.03f * it.w }?.also { matchGain(it, front) }
        fun view(p: Prepared, kind: com.p2m.bodyscan.human.ViewKind): com.p2m.bodyscan.human.PhotoView {
            val vis = p.vis
            val nearL = vis[Lm.L_SHOULDER] + vis[Lm.L_ELBOW] + vis[Lm.L_HIP] + vis[Lm.L_KNEE] >= vis[Lm.R_SHOULDER] + vis[Lm.R_ELBOW] + vis[Lm.R_HIP] + vis[Lm.R_KNEE]
            val zs = if (p.lx[Lm.NOSE] > (p.lx[Lm.L_HIP] + p.lx[Lm.R_HIP]) / 2f) 1f else -1f
            return com.p2m.bodyscan.human.PhotoView(kind, p.w, p.h, p.pxHand, p.mask, p.lx, p.ly, p.minY, p.maxY, zs, nearL)
        }
        return com.p2m.bodyscan.human.PhotoViews(
            view(front, com.p2m.bodyscan.human.ViewKind.FRONT),
            back?.let { view(it, com.p2m.bodyscan.human.ViewKind.BACK) },
            side?.let { view(it, com.p2m.bodyscan.human.ViewKind.SIDE) },
        )
    }

    /** World-space depth of the nose relative to the shoulders: negative = nose toward the camera (facing it), positive = facing away. */
    private fun noseDepthOf(pose: com.p2m.bodyscan.vision.PoseFrame): Float =
        pose.world[Lm.NOSE].z - (pose.world[Lm.L_SHOULDER].z + pose.world[Lm.R_SHOULDER].z) / 2f

    private fun facesCamera(p: Prepared): Boolean {
        val v = p.noseDepth
        return v < -0.03f
    }

    /** Un-mirrors when needed, bleeds the person's edge colours over the background and finds the person bounds. */
    private fun prepare(cf: CapturedFrame, forceMirrored: Boolean?): Prepared? {
        val cat = cf.frame.category ?: return null
        val pose = cf.frame.pose
        val w = cat.width
        val h = cat.height
        val l = pose.image
        // Front camera frames arrive mirrored: the person's left shoulder is then on the image's left.
        val mirrored = forceMirrored ?: (l[Lm.L_SHOULDER].x < l[Lm.R_SHOULDER].x)
        var px = cat.argb.copyOf()
        var catArr = cat.category
        var mask = ByteArray(w * h) { if (cat.category[it].toInt() != 0) 1 else 0 }
        val lx = FloatArray(Lm.COUNT) { l[it].x * w }
        val ly = FloatArray(Lm.COUNT) { l[it].y * h }
        if (mirrored) {
            px = flip(px, w, h); mask = flip(mask, w, h); catArr = flip(catArr, w, h)
            for (i in 0 until Lm.COUNT) lx[i] = w - lx[i]
        }
        keepLargestComponent(mask, w, h)
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x].toInt() != 0) {
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        if (maxX < 0 || maxY - minY < 40) return null
        repeat(ERODE_PASSES) { mask = erode(mask, w, h) }
        val mean = FloatArray(3); var cnt = 0
        for (i in 0 until w * h) if (mask[i].toInt() != 0) { mean[0] += (px[i] shr 16) and 0xFF; mean[1] += (px[i] shr 8) and 0xFF; mean[2] += px[i] and 0xFF; cnt++ }
        if (cnt > 0) for (k in 0..2) mean[k] /= cnt
        // Hands lie against the thighs in many photos: keep them out of the body tile (hole-filled from the clothes next to
        // them) and give them their own small tiles instead.
        val pxHand = px.copyOf()
        bleed(pxHand, mask, w, h)
        val holes = handHoles(catArr, lx, ly, w, h, (maxY - minY + 1).toFloat())
        val bodyMask = ByteArray(w * h) { if (mask[it].toInt() != 0 && holes[it].toInt() == 0) 1 else 0 }
        bleed(px, bodyMask, w, h)
        return Prepared(w, h, px, lx, ly, minX, maxX, minY, maxY, mirrored, mean, FloatArray(Lm.COUNT) { l[it].visibility }, pxHand, noseDepthOf(pose), mask)
    }

    private fun place(atlas: IntArray, p: Prepared, tileX: Int, heightCm: Float, mode: Int, face: FaceAsset? = null): ViewSource {
        val front = mode == MODE_FRONT
        val m = 8
        val cx0 = max(0, p.minX - m); val cy0 = max(0, p.minY - m)
        val cx1 = min(p.w, p.maxX + 1 + m); val cy1 = min(p.h, p.maxY + 1 + m)
        val cw = cx1 - cx0; val ch = cy1 - cy0
        val s = min(min(TILE_W.toFloat() / cw, TILE_H.toFloat() / ch), 2f)
        val outW = floor(cw * s).toInt().coerceAtMost(TILE_W)
        val outH = floor(ch * s).toInt().coerceAtMost(TILE_H)
        for (ay in 0 until outH) for (ax in 0 until outW) {
            val sx = cx0 + (ax + 0.5f) / s - 0.5f
            val sy = cy0 + (ay + 0.5f) / s - 0.5f
            atlas[ay * ATLAS_W + tileX + ax] = bilinear(p.px, p.w, p.h, sx, sy)
        }
        fun lx(i: Int) = p.lx[i]
        fun ly(i: Int) = p.ly[i]
        fun avg(a: Int, b: Int, f: (Int) -> Float) = (f(a) + f(b)) / 2f
        // Avatar +x is the person's left. In a front photo that limb is on the image's right; in a back photo on its left.
        val lIsL = if (front) lx(Lm.L_SHOULDER) > lx(Lm.R_SHOULDER) else lx(Lm.L_SHOULDER) < lx(Lm.R_SHOULDER)
        fun limb(a: Int, b: Int, c: Int, aR: Int, bR: Int, cR: Int, left: Boolean): FloatArray {
            val useL = left == lIsL
            val i = if (useL) intArrayOf(a, b, c) else intArrayOf(aR, bR, cR)
            return floatArrayOf(lx(i[0]), ly(i[0]), lx(i[1]), ly(i[1]), lx(i[2]), ly(i[2]))
        }
        val side = mode == MODE_SIDE
        val vis = p.vis
        // Side photo: the near limb is the better-seen one; both avatar sides map onto it.
        val nearIsL = vis[Lm.L_SHOULDER] + vis[Lm.L_ELBOW] + vis[Lm.L_HIP] + vis[Lm.L_KNEE] >= vis[Lm.R_SHOULDER] + vis[Lm.R_ELBOW] + vis[Lm.R_HIP] + vis[Lm.R_KNEE]
        fun near(a: Int, b: Int, c: Int, aR: Int, bR: Int, cR: Int): FloatArray {
            val i = if (nearIsL) intArrayOf(a, b, c) else intArrayOf(aR, bR, cR)
            return floatArrayOf(lx(i[0]), ly(i[0]), lx(i[1]), ly(i[1]), lx(i[2]), ly(i[2]))
        }
        val zSign = if (lx(Lm.NOSE) > (lx(Lm.L_HIP) + lx(Lm.R_HIP)) / 2f) 1f else -1f
        val pxHeight = (p.maxY - p.minY + 1).toFloat()
        return ViewSource(
            xSign = if (front) 1f else -1f,
            mPerPx = heightCm / 100f / pxHeight,
            soleRow = p.maxY + 1f, topRow = p.minY.toFloat(),
            ankleRow = avg(Lm.L_ANKLE, Lm.R_ANKLE, ::ly), kneeRow = avg(Lm.L_KNEE, Lm.R_KNEE, ::ly),
            hipRow = avg(Lm.L_HIP, Lm.R_HIP, ::ly), shoulderRow = avg(Lm.L_SHOULDER, Lm.R_SHOULDER, ::ly),
            headX = avg(Lm.L_EAR, Lm.R_EAR, ::lx), shoulderX = avg(Lm.L_SHOULDER, Lm.R_SHOULDER, ::lx),
            hipX = avg(Lm.L_HIP, Lm.R_HIP, ::lx), ankleX = avg(Lm.L_ANKLE, Lm.R_ANKLE, ::lx),
            armL = if (side) near(Lm.L_SHOULDER, Lm.L_ELBOW, Lm.L_WRIST, Lm.R_SHOULDER, Lm.R_ELBOW, Lm.R_WRIST) else limb(Lm.L_SHOULDER, Lm.L_ELBOW, Lm.L_WRIST, Lm.R_SHOULDER, Lm.R_ELBOW, Lm.R_WRIST, true),
            armR = if (side) near(Lm.L_SHOULDER, Lm.L_ELBOW, Lm.L_WRIST, Lm.R_SHOULDER, Lm.R_ELBOW, Lm.R_WRIST) else limb(Lm.L_SHOULDER, Lm.L_ELBOW, Lm.L_WRIST, Lm.R_SHOULDER, Lm.R_ELBOW, Lm.R_WRIST, false),
            legL = if (side) near(Lm.L_HIP, Lm.L_KNEE, Lm.L_ANKLE, Lm.R_HIP, Lm.R_KNEE, Lm.R_ANKLE) else limb(Lm.L_HIP, Lm.L_KNEE, Lm.L_ANKLE, Lm.R_HIP, Lm.R_KNEE, Lm.R_ANKLE, true),
            legR = if (side) near(Lm.L_HIP, Lm.L_KNEE, Lm.L_ANKLE, Lm.R_HIP, Lm.R_KNEE, Lm.R_ANKLE) else limb(Lm.L_HIP, Lm.L_KNEE, Lm.L_ANKLE, Lm.R_HIP, Lm.R_KNEE, Lm.R_ANKLE, false),
            cropX = cx0.toFloat(), cropY = cy0.toFloat(), scale = s,
            tileX = tileX.toFloat(), tileW = outW.toFloat(), tileH = outH.toFloat(),
            isSide = side, zSign = zSign,
            headMap = if (mode == MODE_FRONT && face != null) fitHead(face, p) else null,
            handL = if (side) null else handTile(atlas, p, if (lIsL) Lm.L_WRIST else Lm.R_WRIST, if (lIsL) Lm.L_ELBOW else Lm.R_ELBOW, 2 * mode),
            handR = if (side) null else handTile(atlas, p, if (lIsL) Lm.R_WRIST else Lm.L_WRIST, if (lIsL) Lm.R_ELBOW else Lm.L_ELBOW, 2 * mode + 1),
        )
    }

    /**
     * Similarity fit between the face mesh's canonical frame (x right, y up, units of face width) and the front photo,
     * from eyes, nose and mouth corners, so the head photo lines up exactly under the high-resolution face mesh.
     * Result: [m00, m01, tx, m10, m11, ty] with X = m00*cx + m01*cy + tx, Y = m10*cx + m11*cy + ty.
     */
    private fun fitHead(face: FaceAsset, p: Prepared): FloatArray? {
        val v = face.meshVertices
        if (v.size < 3 * 468) return null
        fun c(i: Int) = floatArrayOf(v[3 * i], v[3 * i + 1])
        fun mid(a: Int, b: Int) = c(a).let { x -> c(b).let { y -> floatArrayOf((x[0] + y[0]) / 2f, (x[1] + y[1]) / 2f) } }
        // canonical points (person's left = +x) and the matching pose landmarks in the photo
        val canon = listOf(mid(263, 362), mid(33, 133), c(1), c(291), c(61))
        val photo = listOf(Lm.L_EYE, Lm.R_EYE, Lm.NOSE, MOUTH_L, MOUTH_R).map { floatArrayOf(p.lx[it], p.ly[it]) }
        val n = canon.size
        // a = (cx, -cy) (y flipped to image orientation), b = photo point
        val ax = FloatArray(n) { canon[it][0] }
        val ay = FloatArray(n) { -canon[it][1] }
        val amx = ax.average().toFloat(); val amy = ay.average().toFloat()
        val bmx = photo.map { it[0] }.average().toFloat(); val bmy = photo.map { it[1] }.average().toFloat()
        var dot = 0f; var cross = 0f; var norm = 0f
        for (i in 0 until n) {
            val x = ax[i] - amx; val y = ay[i] - amy
            val bx = photo[i][0] - bmx; val by = photo[i][1] - bmy
            dot += x * bx + y * by; cross += x * by - y * bx; norm += x * x + y * y
        }
        if (norm < 1e-6f) return null
        val kc = dot / norm; val ks = cross / norm      // k*cos, k*sin
        if (kc <= 0f) return null
        // R a = (kc*ax - ks*ay, ks*ax + kc*ay) with ay = -cy  ->  X = kc*cx + ks*cy, Y = ks*cx - kc*cy
        val tx = bmx - (kc * amx - ks * amy)
        val ty = bmy - (ks * amx + kc * amy)
        return floatArrayOf(kc, ks, tx, ks, -kc, ty)
    }

    /**
     * Dedicated head tile: the aligned front photo (hair, ears, beard sides) with the high-resolution face texture
     * blended over it using the face mesh, so the head is one seamless surface. Canonical box -> tile pixels.
     */
    private fun paintHead(atlas: IntArray, p: Prepared, face: FaceAsset, m: FloatArray, hairColor: Int): HeadTile {
        val cx0 = -0.9f; val cx1 = 0.9f; val cy0 = -1.1f; val cy1 = 1.0f
        val y0 = TILE_H
        for (ay in 0 until HEAD_H) for (ax in 0 until HEAD_W) {
            val cx = cx0 + (ax + 0.5f) / HEAD_W * (cx1 - cx0)
            val cy = cy1 - (ay + 0.5f) / HEAD_H * (cy1 - cy0)
            val X = m[0] * cx + m[1] * cy + m[2]
            val Y = m[3] * cx + m[4] * cy + m[5]
            // Outside the person (head outline, background) the bled edge colour would smear into streaks: use the hair colour.
            val inside = maskAt(p, X, Y)
            val photo = bilinear(p.px, p.w, p.h, X, Y)
            val k = ((inside - 0.35f) / 0.3f).coerceIn(0f, 1f)
            atlas[(y0 + ay) * ATLAS_W + ax] = if (k >= 1f) photo else mixRgb(hairColor, photo, k)
        }
        val v = face.meshVertices; val uv = face.meshUvs; val idx = face.meshIndices
        val tex = face.textureArgb; val ts = face.textureSize
        fun tx(i: Int) = (v[3 * i] - cx0) / (cx1 - cx0) * HEAD_W
        fun ty(i: Int) = (cy1 - v[3 * i + 1]) / (cy1 - cy0) * HEAD_H
        for (t in 0 until idx.size / 3) {
            val a = idx[3 * t]; val b = idx[3 * t + 1]; val c = idx[3 * t + 2]
            val ax = tx(a); val ay = ty(a); val bx = tx(b); val by = ty(b); val cx = tx(c); val cy = ty(c)
            val den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
            if (kotlin.math.abs(den) < 1e-6f) continue
            val minX = max(0, floor(minOf(ax, bx, cx)).toInt()); val maxX = min(HEAD_W - 1, kotlin.math.ceil(maxOf(ax, bx, cx)).toInt())
            val minY = max(0, floor(minOf(ay, by, cy)).toInt()); val maxY = min(HEAD_H - 1, kotlin.math.ceil(maxOf(ay, by, cy)).toInt())
            for (py in minY..maxY) for (px in minX..maxX) {
                val sx = px + 0.5f; val sy = py + 0.5f
                val l1 = ((by - cy) * (sx - cx) + (cx - bx) * (sy - cy)) / den
                val l2 = ((cy - ay) * (sx - cx) + (ax - cx) * (sy - cy)) / den
                val l3 = 1f - l1 - l2
                if (l1 < -0.01f || l2 < -0.01f || l3 < -0.01f) continue
                val u = (l1 * uv[2 * a] + l2 * uv[2 * b] + l3 * uv[2 * c]) * ts
                val w = (l1 * uv[2 * a + 1] + l2 * uv[2 * b + 1] + l3 * uv[2 * c + 1]) * ts
                val s = bilinearArgb(tex, ts, ts, u - 0.5f, w - 0.5f)
                // Smooth elliptical feather (the mesh outline itself is jagged): full strength inside, fading to the photo at the rim.
                val ecx = (cx0 + (px + 0.5f) / HEAD_W * (cx1 - cx0)) / 0.5f
                val ecy = (cy1 - (py + 0.5f) / HEAD_H * (cy1 - cy0)) / 0.64f
                val e = kotlin.math.sqrt(ecx * ecx + ecy * ecy)
                val k = ((0.97f - e) / 0.30f).coerceIn(0f, 1f)
                val alpha = (s ushr 24) / 255f * (k * k * (3f - 2f * k))
                if (alpha <= 0f) continue
                val i = (y0 + py) * ATLAS_W + px
                val d = atlas[i]
                fun mix(sh: Int) = ((((s shr sh) and 0xFF) * alpha + ((d shr sh) and 0xFF) * (1f - alpha)) + 0.5f).toInt().coerceIn(0, 255)
                atlas[i] = (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
        }
        return HeadTile(0f, y0.toFloat(), HEAD_W.toFloat(), HEAD_H.toFloat(), cx0, cx1, cy0, cy1)
    }

    private fun maskAt(p: Prepared, x: Float, y: Float): Float {
        val xf = x.coerceIn(0f, p.w - 1f); val yf = y.coerceIn(0f, p.h - 1f)
        val x0 = xf.toInt(); val y0 = yf.toInt(); val x1 = min(x0 + 1, p.w - 1); val y1 = min(y0 + 1, p.h - 1)
        val fx = xf - x0; val fy = yf - y0
        fun v(xx: Int, yy: Int) = if (p.mask[yy * p.w + xx].toInt() != 0) 1f else 0f
        val top = v(x0, y0) + (v(x1, y0) - v(x0, y0)) * fx; val bot = v(x0, y1) + (v(x1, y1) - v(x0, y1)) * fx
        return top + (bot - top) * fy
    }

    private fun mixRgb(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((((a shr s) and 0xFF) * (1f - t) + ((b shr s) and 0xFF) * t) + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Bilinear sample keeping the alpha channel (straight alpha). */
    private fun bilinearArgb(px: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val xf = x.coerceIn(0f, w - 1f); val yf = y.coerceIn(0f, h - 1f)
        val x0 = xf.toInt(); val y0 = yf.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = xf - x0; val fy = yf - y0
        fun ch(shift: Int): Int {
            val a = (px[y0 * w + x0] ushr shift) and 0xFF; val b = (px[y0 * w + x1] ushr shift) and 0xFF
            val c = (px[y1 * w + x0] ushr shift) and 0xFF; val d = (px[y1 * w + x1] ushr shift) and 0xFF
            val top = a + (b - a) * fx; val bot = c + (d - c) * fx
            return (top + (bot - top) * fy + 0.5f).toInt().coerceIn(0, 255)
        }
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Marks the hand pixels (skin-labelled, near each wrist) so the body tile can be built without them. */
    private fun handHoles(cat: ByteArray, lx: FloatArray, ly: FloatArray, w: Int, h: Int, personPx: Float): ByteArray {
        val holes = ByteArray(w * h)
        val r = 0.17f * personPx
        for ((wr, el) in listOf(Lm.L_WRIST to Lm.L_ELBOW, Lm.R_WRIST to Lm.R_ELBOW)) {
            val cx = lx[wr] + 0.35f * (lx[wr] - lx[el]); val cy = ly[wr] + 0.35f * (ly[wr] - ly[el])
            for (y in max(0, (cy - r).toInt())..min(h - 1, (cy + r).toInt())) for (x in max(0, (cx - r).toInt())..min(w - 1, (cx + r).toInt())) {
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy <= r * r && cat[y * w + x].toInt() == 2) holes[y * w + x] = 1
            }
        }
        repeat(2) {
            val c = holes.copyOf()
            for (y in 1 until h - 1) for (x in 1 until w - 1) if (c[y * w + x].toInt() == 0 &&
                (c[y * w + x - 1].toInt() != 0 || c[y * w + x + 1].toInt() != 0 || c[(y - 1) * w + x].toInt() != 0 || c[(y + 1) * w + x].toInt() != 0)
            ) holes[y * w + x] = 1
        }
        return holes
    }

    /** Paints a small tile of the (un-holed) photo around the hand beyond [wrist] and returns its placement. */
    private fun handTile(atlas: IntArray, p: Prepared, wrist: Int, elbow: Int, slot: Int): FloatArray {
        val personPx = (p.maxY - p.minY + 1).toFloat()
        val dx = p.lx[wrist] - p.lx[elbow]; val dy = p.ly[wrist] - p.ly[elbow]
        val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
        val handPx = 0.105f * personPx
        val cx = p.lx[wrist] + dx / len * 0.45f * handPx
        val cy = p.ly[wrist] + dy / len * 0.45f * handPx
        val half = 0.8f * handPx
        val ax = 512 + slot * HAND_T
        val ay = TILE_H
        for (j in 0 until HAND_T) for (i in 0 until HAND_T) {
            val sx = cx - half + (i + 0.5f) / HAND_T * 2f * half
            val sy = cy - half + (j + 0.5f) / HAND_T * 2f * half
            atlas[(ay + j) * ATLAS_W + ax + i] = bilinear(p.pxHand, p.w, p.h, sx, sy)
        }
        return floatArrayOf(cx, cy, half, ax.toFloat(), ay.toFloat())
    }

    // ---- pixel helpers ----------------------------------------------------------------------------------------

    /** Scales the back photo so its mean person colour matches the front photo (hides the seam at the sides). */
    private fun matchGain(back: Prepared, front: Prepared) {
        val g = FloatArray(3) { if (back.mean[it] > 1f) (front.mean[it] / back.mean[it]).coerceIn(0.75f, 1.33f) else 1f }
        for (i in back.px.indices) {
            val c = back.px[i]
            val r = (((c shr 16) and 0xFF) * g[0]).toInt().coerceIn(0, 255)
            val gg = (((c shr 8) and 0xFF) * g[1]).toInt().coerceIn(0, 255)
            val b = ((c and 0xFF) * g[2]).toInt().coerceIn(0, 255)
            back.px[i] = (0xFF shl 24) or (r shl 16) or (gg shl 8) or b
            val h = back.pxHand[i]
            val hr = (((h shr 16) and 0xFF) * g[0]).toInt().coerceIn(0, 255)
            val hg = (((h shr 8) and 0xFF) * g[1]).toInt().coerceIn(0, 255)
            val hb = ((h and 0xFF) * g[2]).toInt().coerceIn(0, 255)
            back.pxHand[i] = (0xFF shl 24) or (hr shl 16) or (hg shl 8) or hb
        }
    }

    private fun flip(a: IntArray, w: Int, h: Int): IntArray {
        val o = IntArray(a.size)
        for (y in 0 until h) for (x in 0 until w) o[y * w + w - 1 - x] = a[y * w + x]
        return o
    }

    private fun flip(a: ByteArray, w: Int, h: Int): ByteArray {
        val o = ByteArray(a.size)
        for (y in 0 until h) for (x in 0 until w) o[y * w + w - 1 - x] = a[y * w + x]
        return o
    }

    private fun erode(m: ByteArray, w: Int, h: Int): ByteArray {
        val o = ByteArray(m.size)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            if (m[i].toInt() != 0 && m[i - 1].toInt() != 0 && m[i + 1].toInt() != 0 && m[i - w].toInt() != 0 && m[i + w].toInt() != 0) o[i] = 1
        }
        return o
    }

    /** Keeps only the largest 4-connected person island so stray background speckles/mats are dropped. */
    private fun keepLargestComponent(mask: ByteArray, w: Int, h: Int) {
        val n = w * h
        val label = IntArray(n)
        val queue = IntArray(n)
        var bestLabel = 0; var bestSize = 0; var cur = 0
        for (i in 0 until n) {
            if (mask[i].toInt() == 0 || label[i] != 0) continue
            cur++
            var head = 0; var tail = 0
            queue[tail++] = i; label[i] = cur
            while (head < tail) {
                val p = queue[head++]
                val x = p % w; val y = p / w
                if (x > 0 && mask[p - 1].toInt() != 0 && label[p - 1] == 0) { label[p - 1] = cur; queue[tail++] = p - 1 }
                if (x < w - 1 && mask[p + 1].toInt() != 0 && label[p + 1] == 0) { label[p + 1] = cur; queue[tail++] = p + 1 }
                if (y > 0 && mask[p - w].toInt() != 0 && label[p - w] == 0) { label[p - w] = cur; queue[tail++] = p - w }
                if (y < h - 1 && mask[p + w].toInt() != 0 && label[p + w] == 0) { label[p + w] = cur; queue[tail++] = p + w }
            }
            if (tail > bestSize) { bestSize = tail; bestLabel = cur }
        }
        if (bestLabel > 0) for (i in 0 until n) if (label[i] != bestLabel) mask[i] = 0
    }

    /** Spreads person-edge colours outward over background pixels (in place), so edge samples never show the backdrop. */
    private fun bleed(px: IntArray, mask: ByteArray, w: Int, h: Int) {
        val filled = mask.copyOf()
        repeat(FILL_PASSES) {
            val add = ArrayList<Int>()
            val col = ArrayList<Int>()
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                if (filled[i].toInt() != 0) continue
                val n = when {
                    filled[i - 1].toInt() != 0 -> i - 1
                    filled[i + 1].toInt() != 0 -> i + 1
                    filled[i - w].toInt() != 0 -> i - w
                    filled[i + w].toInt() != 0 -> i + w
                    else -> -1
                }
                if (n >= 0) { add.add(i); col.add(px[n]) }
            }
            for (k in add.indices) { px[add[k]] = col[k]; filled[add[k]] = 1 }
        }
    }

    private fun bilinear(px: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val xf = x.coerceIn(0f, w - 1f); val yf = y.coerceIn(0f, h - 1f)
        val x0 = xf.toInt(); val y0 = yf.toInt()
        val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = xf - x0; val fy = yf - y0
        fun ch(shift: Int): Int {
            val a = (px[y0 * w + x0] shr shift) and 0xFF; val b = (px[y0 * w + x1] shr shift) and 0xFF
            val c = (px[y1 * w + x0] shr shift) and 0xFF; val d = (px[y1 * w + x1] shr shift) and 0xFF
            val top = a + (b - a) * fx; val bot = c + (d - c) * fx
            return (top + (bot - top) * fy + 0.5f).toInt().coerceIn(0, 255)
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Piecewise-linear lookup with linear extrapolation; [k] ascending. */
private const val HAND_TILE = 192f

private fun interp(k: FloatArray, v: FloatArray, x: Float): Float {
    if (k.size == 1) return v[0]
    var i = 0
    while (i < k.size - 2 && x > k[i + 1]) i++
    val t = (x - k[i]) / (k[i + 1] - k[i])
    return v[i] + (v[i + 1] - v[i]) * t
}

/** Maps avatar-space points (metres) to atlas UVs for one photo. */
internal class ViewMapper(
    private val s: ViewSource, private val layout: AvatarLayout, private val aw: Int, private val ah: Int,
    private val head: HeadTile? = null,
) {
    /** Lateral axis of this photo: avatar x for front/back photos, avatar z (forward) for the side photo. */
    private val sgn = if (s.isSide) s.zSign else s.xSign
    private val yK: FloatArray
    private val yV: FloatArray
    private val rowK: FloatArray
    private val xV: FloatArray

    init {
        // Avatar height -> photo row, anchored at the joints so features land where the photo has them.
        val ys = ArrayList<Float>(); val rows = ArrayList<Float>()
        fun key(y: Float, row: Float) {
            if (ys.isEmpty() || (y > ys.last() + 1e-3f && row < rows.last() - 1f)) { ys.add(y); rows.add(row) }
        }
        key(0f, s.soleRow)
        key(layout.worldOf("ankle_L").y, s.ankleRow)
        key(layout.worldOf("knee_L").y, s.kneeRow)
        key(layout.worldOf("hip_L").y, s.hipRow)
        key(layout.worldOf("shoulder_L").y, s.shoulderRow)
        key(layout.headCenter.y + layout.head.ry, s.topRow)
        yK = ys.toFloatArray(); yV = rows.toFloatArray()
        // Photo row -> body centre column.
        val rk = ArrayList<Float>(); val xs = ArrayList<Float>()
        fun cKey(row: Float, x: Float) { if (rk.isEmpty() || row > rk.last() + 1f) { rk.add(row); xs.add(x) } }
        cKey(s.topRow, s.headX); cKey(s.shoulderRow, s.shoulderX); cKey(s.hipRow, s.hipX)
        cKey(s.ankleRow, s.ankleX); cKey(s.soleRow, s.ankleX)
        rowK = rk.toFloatArray(); xV = xs.toFloatArray()
    }

    private fun globalPoint(x: Float, y: Float): FloatArray {
        val row = interp(yK, yV, y)
        val cx = interp(rowK, xV, row)
        return floatArrayOf(cx + sgn * x / s.mPerPx, row)
    }

    private fun avatarPts(names: Array<String>): FloatArray {
        val out = FloatArray(6)
        for (i in 0 until 3) { val p = layout.posedWorld(names[i]); out[2 * i] = if (s.isSide) p.z else p.x; out[2 * i + 1] = p.y }
        return out
    }

    private val armAvatarL by lazy { avatarPts(arrayOf("shoulder_L", "elbow_L", "wrist_L")) }
    private val armAvatarR by lazy { avatarPts(arrayOf("shoulder_R", "elbow_R", "wrist_R")) }
    private val legAvatarL by lazy { avatarPts(arrayOf("hip_L", "knee_L", "ankle_L")) }
    private val legAvatarR by lazy { avatarPts(arrayOf("hip_R", "knee_R", "ankle_R")) }

    /** Rigid piecewise mapping along a limb (shoulder-elbow-wrist or hip-knee-ankle), falling back to the global one. */
    private fun limbPoint(a: FloatArray, img: FloatArray, x: Float, y: Float): FloatArray {
        var bestK = 0; var bestD = Float.MAX_VALUE
        for (k in 0..1) {
            val dx = a[2 * k + 2] - a[2 * k]; val dy = a[2 * k + 3] - a[2 * k + 1]
            val l2 = dx * dx + dy * dy
            if (l2 < 1e-8f) return globalPoint(x, y)
            val t = (((x - a[2 * k]) * dx + (y - a[2 * k + 1]) * dy) / l2).coerceIn(0f, 1f)
            val ex = x - (a[2 * k] + t * dx); val ey = y - (a[2 * k + 1] + t * dy)
            val d = ex * ex + ey * ey
            if (d < bestD) { bestD = d; bestK = k }
        }
        val k = bestK
        val dx = a[2 * k + 2] - a[2 * k]; val dy = a[2 * k + 3] - a[2 * k + 1]
        val t = ((x - a[2 * k]) * dx + (y - a[2 * k + 1]) * dy) / (dx * dx + dy * dy)
        val idx = img[2 * k + 2] - img[2 * k]; val idy = img[2 * k + 3] - img[2 * k + 1]
        if (idx * idx + idy * idy < 9f) return globalPoint(x, y)   // elbow/wrist landmarks collapsed (occluded): do not smear
        val bx = img[2 * k] + t * idx; val by = img[2 * k + 1] + t * idy
        val lx = x - (a[2 * k] + t * dx); val ly = y - (a[2 * k + 1] + t * dy)
        // avatar (x right, y up) -> photo pixels (x right or left, y down)
        val tx = sgn * lx / s.mPerPx; val ty = -ly / s.mPerPx
        val rot = atan2(idy, idx) - atan2(-dy, sgn * dx)
        val c = cos(rot); val sn = sin(rot)
        return floatArrayOf(bx + tx * c - ty * sn, by + tx * sn + ty * c)
    }

    val hasHead: Boolean get() = head != null

    /** UV for a point given in the face mesh canonical frame, or null when this photo has no head fit. */
    fun headUv(cx: Float, cy: Float): FloatArray? {
        val h = head ?: return null
        val u = (h.tileX + ((cx - h.cx0) / (h.cx1 - h.cx0)).coerceIn(0.002f, 0.998f) * h.w) / aw
        val v = (h.tileY + ((h.cy1 - cy) / (h.cy1 - h.cy0)).coerceIn(0.002f, 0.998f) * h.h) / ah
        return floatArrayOf(u, 1f - v)
    }

    /** UV for an avatar-space point on [limb] ("armL", "armR", "legL", "legR") or on the trunk/head when null. */
    fun uv(limb: String?, p: V3, isHand: Boolean = false): FloatArray {
        val lat = if (s.isSide) p.z else p.x
        val pt = when (limb) {
            "armL" -> limbPoint(armAvatarL, s.armL, lat, p.y)
            "armR" -> limbPoint(armAvatarR, s.armR, lat, p.y)
            "legL" -> limbPoint(legAvatarL, s.legL, lat, p.y)
            "legR" -> limbPoint(legAvatarR, s.legR, lat, p.y)
            else -> globalPoint(lat, p.y)
        }
        if (isHand) {
            val hd = if (limb == "armL") s.handL else if (limb == "armR") s.handR else null
            if (hd != null) {
                val tu = ((pt[0] - (hd[0] - hd[2])) / (2f * hd[2])).coerceIn(0.01f, 0.99f)
                val tv = ((pt[1] - (hd[1] - hd[2])) / (2f * hd[2])).coerceIn(0.01f, 0.99f)
                return floatArrayOf((hd[3] + tu * HAND_TILE) / aw, 1f - (hd[4] + tv * HAND_TILE) / ah)
            }
        }
        val u = (s.tileX + (pt[0] - s.cropX) * s.scale).coerceIn(s.tileX + 1f, s.tileX + s.tileW - 1f) / aw
        val v = ((pt[1] - s.cropY) * s.scale).coerceIn(1f, s.tileH - 1f) / ah
        return floatArrayOf(u, 1f - v)   // Filament samples v from the bottom row
    }
}

/** Gives every body part atlas UVs: front-facing triangles read the front photo, back-facing ones the back photo. */
object BodyProjection {
    private val ARM_PARTS = setOf("deltoid", "upperArm", "foreArm", "hand")
    private val LEG_PARTS = setOf("thigh", "shin", "shoe")

    fun apply(layout: AvatarLayout, parts: List<AvatarPart>, body: BodyTexture, hasFace: Boolean): List<AvatarPart> {
        val front = ViewMapper(body.front, layout, body.width, body.height, body.head)
        val back = body.back?.let { ViewMapper(it, layout, body.width, body.height) } ?: front
        val side = body.side?.let { ViewMapper(it, layout, body.width, body.height) }
        return parts.map { part ->
            val name = part.id.substringBefore('_')
            val sideId = part.id.substringAfter('_', "")
            val limb = when {
                name in ARM_PARTS && sideId.isNotEmpty() -> "arm$sideId"
                name in LEG_PARTS && sideId.isNotEmpty() -> "leg$sideId"
                else -> null
            }
            val flat = name == "ear" && !front.hasHead
            val flatFront = hasFace && !front.hasHead && (name == "neck" || name == "skull")   // the face mesh supplies the front of the face
            project(layout, part, limb, front, back, side, flat, flatFront, body)
        }
    }

    private fun project(
        layout: AvatarLayout, part: AvatarPart, limb: String?, front: ViewMapper, back: ViewMapper, side: ViewMapper?,
        flat: Boolean, flatFront: Boolean, body: BodyTexture,
    ): AvatarPart {
        val m = part.mesh
        val rot = layout.posedRotation(part.joint)
        val jw = layout.posedWorld(part.joint)
        val tris = m.indices.size / 3
        val pos = FloatArray(tris * 9); val nrm = FloatArray(tris * 9); val uv = FloatArray(tris * 6)
        val idx = IntArray(tris * 3)
        val wp = arrayOfNulls<V3>(3)
        val lps = arrayOfNulls<V3>(3)
        val isHandPart = part.id.startsWith("hand")
        val isNeck = part.id == "neck"
        val isHeadPart = part.id == "skull" || part.id == "hair" || part.id.startsWith("ear") || isNeck
        val hc = layout.headCenter - layout.worldOf("head")
        val hw = layout.head.width * 0.97f
        val hcy = -0.04f * layout.head.ry * 2f
        for (t in 0 until tris) {
            var nzSum = 0f
            var nxSum = 0f
            var angMin = Float.MAX_VALUE
            var angMax = -Float.MAX_VALUE
            for (k in 0 until 3) {
                val vi = m.indices[t * 3 + k]
                val lp = V3(m.positions[vi * 3], m.positions[vi * 3 + 1], m.positions[vi * 3 + 2])
                wp[k] = jw + rot.rotate(lp)
                val wn = rot.rotate(V3(m.normals[vi * 3], m.normals[vi * 3 + 1], m.normals[vi * 3 + 2]))
                nzSum += wn.z
                nxSum += wn.x
                val ang = kotlin.math.atan2(kotlin.math.abs(wn.x), wn.z)   // angle from the front direction, 0..PI
                if (ang < angMin) angMin = ang
                if (ang > angMax) angMax = ang
                lps[k] = lp
            }
            // Choose the photo per quad column (mid-angle of the triangle), so the seams are straight, not saw-toothed.
            val mid = (angMin + angMax) / 2f
            val isFront = mid < (Math.PI / 2).toFloat()
            // Side-facing triangles read the side photo (both avatar sides map onto it, the far one mirrored).
            val backMissing = body.back == null && !isFront
            val sideFrom = kotlin.math.atan(if (limb != null) 2.6f else 1.7f)
            val useSide = side != null && mid > sideFrom && mid < Math.PI.toFloat() - sideFrom
            for (k in 0 until 3) {
                val vi = m.indices[t * 3 + k]
                val o = t * 3 + k
                System.arraycopy(m.positions, vi * 3, pos, o * 3, 3)
                System.arraycopy(m.normals, vi * 3, nrm, o * 3, 3)
                val lpk = lps[k]!!
                val hu = if (isHeadPart && front.hasHead && (part.id.startsWith("ear") || mid <= kotlin.math.atan(5f)))
                    (if (isNeck) front.headUv((wp[k]!!.x - layout.headCenter.x) / hw, ((wp[k]!!.y - layout.headCenter.y) - hcy) / hw)
                    else front.headUv((lpk.x - hc.x) / hw, ((lpk.y - hc.y) - hcy) / hw)) else null
                val patch = if (backMissing && !(side != null && useSide) && body.patchUV.size >= 10) patchKind(part.id) else -1
                val q = hu ?: if (patch >= 0) floatArrayOf(body.patchUV[2 * patch], 1f - body.patchUV[2 * patch + 1])
                else if (flat || (flatFront && isFront)) floatArrayOf(body.flatU, 1f - body.flatV)
                else (if (useSide && !isHandPart) side!! else if (isFront) front else back).uv(limb, wp[k]!!, isHandPart)
                uv[o * 2] = q[0]; uv[o * 2 + 1] = q[1]
                idx[o] = o
            }
        }
        return AvatarPart(part.id, part.joint, PartMaterial.PHOTO, MeshData(pos, nrm, idx, uv))
    }
}

/** Head tile of the atlas: canonical face-mesh coordinates [cx0..cx1] x [cy0..cy1] (y up) span the tile. */
class HeadTile(
    val tileX: Float, val tileY: Float, val w: Float, val h: Float,
    val cx0: Float, val cx1: Float, val cy0: Float, val cy1: Float,
)

/** Which flat colour patch (0 skin, 1 hair, 2 top, 3 bottom, 4 shoes) stands in for a part's back when there is no back photo. */
private fun patchKind(id: String): Int = when (id.substringBefore('_')) {
    "skull", "hair" -> 1
    "neck", "ear", "hand" -> 0
    "torso", "deltoid", "upperArm", "foreArm" -> 2
    "pelvis", "thigh", "shin" -> 3
    "shoe" -> 4
    else -> 2
}
