package com.p2m.bodyscan.human

import com.p2m.bodyscan.measure.ColorMath
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Heights (m, same frame as the mesh, feet at y = 0) of the avatar's joints that match the photo landmarks. */
class AvatarLandmarks(
    val soleY: Float, val ankleY: Float, val kneeY: Float, val hipY: Float, val shoulderY: Float, val topY: Float,
    /** Optional head anchors (eye line, mouth line) so the chin/neck line up with the photo face; NaN = unknown. */
    val eyeY: Float = Float.NaN, val mouthY: Float = Float.NaN,
)

/**
 * The sharp face (portrait) painted in the canonical face frame (see BodyTextureFactory.paintHead), plus the
 * similarity [m] = [a, b, tx, c, d, ty] taking avatar (x, y) to canonical (cx, cy). [minY]: lowest body height it may touch.
 */
class FaceProjection(
    val argb: IntArray, val atlasW: Int, val tileX: Int, val tileY: Int, val tileW: Int, val tileH: Int,
    val cx0: Float, val cx1: Float, val cy0: Float, val cy1: Float, val m: FloatArray, val minY: Float,
)

/**
 * Bakes the scan photos into the body's UV atlas: every texel's 3D position is projected into each photo (front,
 * back, side) with a landmark-driven mapping and the photos are blended by how squarely they see the surface.
 * Pure Kotlin, deterministic, JVM-testable. Output is opaque ARGB, row 0 = top (OBJ v flipped).
 */
object HumanTextureBaker {
    const val SIZE = 1536
    private const val DEPTH_CELL = 0.004f
    private const val DEPTH_TOL = 0.015f
    /** Debug / test only: bake from this view alone. */
    @Volatile internal var debugOnly: ViewKind? = null
    @Volatile internal var debugPrint = false
    /** Debug: per texel, which projector dominated (front red, back green, side blue, side-mirror cyan, none dark). */
    @Volatile internal var debugSource: IntArray? = null

    /**
     * One limb segment's mapping into a photo: avatar 2D segment a->b (view plane, metres) onto the photo's landmark
     * segment A->B (pixels). Along the limb it stretches to the photo's joints, across it scales by the photo's own limb
     * width. [trans]: translation + uniform scale only (feet, or when the landmarks look unreliable).
     */
    private class SegMap(
        val ax: Float, val ay: Float, val bx: Float, val by: Float,
        val pax: Float, val pay: Float, val pbx: Float, val pby: Float,
        val kG: Float, val kPerp: Float, val off: Float, val radiusPx: Float, val trans: Boolean,
        /** Chroma of the photo limb along its centre line (skin, or the sleeve), null if unknown. */
        val ref: FloatArray? = null,
        val refRgb: Int = 0,
    ) {
        fun map(u: Float, vv: Float, out: FloatArray) {
            if (trans) { out[0] = pax + (u - ax) * kG; out[1] = pay + (vv - ay) * kG; return }
            val abx = bx - ax; val aby = by - ay
            val l = kotlin.math.sqrt(abx * abx + aby * aby)
            val qx = u - ax; val qy = vv - ay
            val t = ((qx * abx + qy * aby) / (l * l)).coerceIn(-0.35f, 1.35f)
            val d = (qx * -aby + qy * abx) / l
            val pbxr = pbx - pax; val pbyr = pby - pay
            val pl = kotlin.math.sqrt(pbxr * pbxr + pbyr * pbyr)
            val nx = -pbyr / pl; val ny = pbxr / pl
            val dd = d * kPerp + off
            out[0] = pax + t * pbxr + dd * nx
            out[1] = pay + t * pbyr + dd * ny
        }

        /** Pixel distance from (col, row) to the photo segment along t in [minT, 1]. */
        fun distTo(col: Float, row: Float, minT: Float = 0f): Float {
            val ex = pbx - pax; val ey = pby - pay
            val l2 = ex * ex + ey * ey
            val t = if (l2 < 1e-6f) 0f else (((col - pax) * ex + (row - pay) * ey) / l2).coerceIn(minT, 1f)
            val dx = col - (pax + t * ex); val dy = row - (pay + t * ey)
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }
    }

    /** Maps avatar points into one photo. */
    private class Projector(
        val v: PhotoView, lm: AvatarLandmarks, pos: FloatArray, nVerts: Int, val mirror: Boolean = false,
        idx: IntArray? = null, val parts: BodyParts? = null,
        /** Photo row for the avatar's hip anchor (NaN: MediaPipe's hip landmarks); see [registerHip]. */
        hipRow: Float = Float.NaN,
        private val clothHint: Array<FloatArray?>? = null,
        private val skinHint: FloatArray? = null,
    ) {
        /** Mildly sharpened copy of the photo (the live frames are small and soft). */
        val px: IntArray = sharpen(v.px, v.w, v.h)

        /** Discs (col, row, radius) around the palm/fingers and wrist cuff: their pixels must not paint torso/thighs behind them. */
        val hands: List<FloatArray> = run {
            val pxH = (v.maxY - v.minY + 1).toFloat()
            fun palmZone(w: Int, a: Int, b: Int): FloatArray {
                val kx = (v.lx[a] + v.lx[b]) / 2f; val ky = (v.ly[a] + v.ly[b]) / 2f
                return floatArrayOf(0.35f * v.lx[w] + 0.65f * kx, 0.35f * v.ly[w] + 0.65f * ky, 0.055f * pxH)
            }
            fun wristZone(w: Int) = floatArrayOf(v.lx[w], v.ly[w], 0.032f * pxH)
            listOf(palmZone(15, 17, 19), palmZone(16, 18, 20), wristZone(15), wristZone(16))
        }

        fun inHandZone(col: Float, row: Float): Boolean {
            for (h in hands) { val dx = col - h[0]; val dy = row - h[1]; if (dx * dx + dy * dy < h[2] * h[2]) return true }
            return false
        }

        fun handZoneDist(col: Float, row: Float): Float {
            var best = Float.MAX_VALUE
            for (h in hands) {
                val d = kotlin.math.sqrt((col - h[0]) * (col - h[0]) + (row - h[1]) * (row - h[1])) / h[2]
                if (d < best) best = d
            }
            return best
        }

        /** Torso cloth colour sampled along the front centerline at height [y] (null when background/skin/invalid). */
        fun centerClothAt(y: Float): FloatArray? {
            val row = rowOf(y).toInt()
            if (row !in 0 until v.h) return null
            val c0 = lerp(axisX, y).toInt()
            val cs = ArrayList<Int>()
            for (dx in -4..4) {
                val x = c0 + dx
                if (x in 0 until v.w && v.mask[row * v.w + x].toInt() != 0) cs.add(px[row * v.w + x])
            }
            return if (cs.size < 3) null else chroma(medianColor(cs))
        }

        /** Outer-chest / lapel cloth colour sampled halfway between spine and shoulder sockets (captures jacket panels on suits). */
        fun sideClothAt(y: Float): FloatArray? {
            val row = rowOf(y).toInt()
            if (row !in 0 until v.h) return null
            val c0 = lerp(axisX, y)
            val off = (0.28f * abs(v.lx[11] - v.lx[12])).coerceIn(6f, 120f)
            val cs = ArrayList<Int>()
            for (sgn in floatArrayOf(-1f, 1f)) {
                val cx = (c0 + sgn * off).toInt()
                for (dx in -2..2) {
                    val x = cx + dx
                    if (x in 0 until v.w && v.mask[row * v.w + x].toInt() != 0 && !inArm(x + 0.5f, row + 0.5f, 1f, 0f)) cs.add(px[row * v.w + x])
                }
            }
            return if (cs.size < 3) null else chroma(medianColor(cs))
        }

        /** Lower-body leg garment colour sampled along left & right thigh/shin centerlines (and pelvic midline near hipY) at height [y]. */
        fun legClothAt(y: Float, hipY: Float, kneeY: Float, ankleY: Float): FloatArray? {
            if (y > hipY + 0.13f || y < ankleY + 0.03f) return null
            val row = rowOf(y).toInt()
            if (row !in 0 until v.h) return null
            val cs = ArrayList<Int>()
            for ((a, b) in listOf(23 to 25, 24 to 26, 25 to 27, 26 to 28)) {
                val ya = v.ly[a]; val yb = v.ly[b]
                val span = abs(yb - ya).coerceAtLeast(10f)
                val yTop = min(ya, yb) - span * 0.22f
                val yBot = max(ya, yb) + 2f
                if (row < yTop || row > yBot) continue
                val t = if (abs(yb - ya) < 2f) 0f else ((row - ya) / (yb - ya)).coerceIn(0f, 1f)
                val cx = (v.lx[a] + t * (v.lx[b] - v.lx[a])).toInt()
                for (dx in -2..2) {
                    val x = cx + dx
                    if (x in 0 until v.w && v.mask[row * v.w + x].toInt() != 0 &&
                        !inArm(x + 0.5f, row + 0.5f, 1.35f, 0f) && handZoneDist(x + 0.5f, row + 0.5f) > 1.45f
                    ) cs.add(px[row * v.w + x])
                }
            }
            // Fallback near hip/pelvis when arms/wrists hang near landmarks 23/24: sample the lower pelvic midline safely away from hands.
            if (cs.size < 3 && y >= hipY - 0.10f) {
                val midX = ((v.lx[23] + v.lx[24]) * 0.5f).toInt()
                for (dx in -4..4 step 2) {
                    val x = midX + dx
                    if (x in 0 until v.w && v.mask[row * v.w + x].toInt() != 0 &&
                        !inArm(x + 0.5f, row + 0.5f, 1.25f, 0f) && handZoneDist(x + 0.5f, row + 0.5f) > 1.35f
                    ) cs.add(px[row * v.w + x])
                }
            }
            return if (cs.size < 3) null else chroma(medianColor(cs))
        }

        /** True when the photo's forearm (t=0.25..0.70) or lower upperarm (t=0.68..0.88) matches [skinChroma]. */
        fun limbPartIsSkin(g: Int, t0: Float, t1: Float, skinChroma: FloatArray): Boolean {
            val s = segs[g] ?: return false
            var skinCnt = 0; var tot = 0
            for (k in 0..4) {
                val t = t0 + (t1 - t0) * k / 4f
                val cx = (s.pax + t * (s.pbx - s.pax)).toInt()
                val cy = (s.pay + t * (s.pby - s.pay)).toInt()
                if (cx in 0 until v.w && cy in 0 until v.h && v.mask[cy * v.w + cx].toInt() != 0) {
                    tot++
                    if (skinLike(px[cy * v.w + cx], skinChroma)) skinCnt++
                }
            }
            return tot >= 2 && skinCnt * 2 >= tot
        }

        /** Avatar height (m) where upper-arm [g] transitions from sleeve to bare skin in this photo (NaN if full sleeve). */
        fun sleeveEndY(g: Int, skinChroma: FloatArray): Float {
            val s = segs[g] ?: return Float.NaN
            var run = 0; var firstT = Float.NaN
            for (k in 2..46) {
                val t = k / 50f
                val cx = (s.pax + t * (s.pbx - s.pax)).toInt()
                val cy = (s.pay + t * (s.pby - s.pay)).toInt()
                if (cx in 0 until v.w && cy in 0 until v.h && v.mask[cy * v.w + cx].toInt() != 0 && skinLike(px[cy * v.w + cx], skinChroma)) {
                    if (run == 0) firstT = t
                    if (++run >= 2) return -(s.ay + firstT * (s.by - s.ay))
                } else {
                    run = 0; firstT = Float.NaN
                }
            }
            return Float.NaN
        }

        private val ys: FloatArray
        private val rows: FloatArray
        private val axisX: FloatArray
        private val sideZ: FloatArray
        val dist: IntArray = insideDistance(v.mask, v.w, v.h)

        /** Limb segment maps by body-part group (null: torso / unknown). */
        val segs = arrayOfNulls<SegMap>(BodyParts.G)
        private var depth: FloatArray? = null
        private var dW = 0; private var dH = 0; private var dU0 = 0f
        private val depthSign = if (v.nearLeft != mirror) 1f else -1f
        private val shoulderY = lm.shoulderY
        /** Rows added to the photo's hip landmarks (see hipRatio). */
        private var hipShift = 0f

        init {
            if (!hipRow.isNaN()) hipShift = hipRow - (v.ly[23] + v.ly[24]) / 2f
            val ch = anchorChain(v, lm, hipRow)
            ys = ch[0]; rows = ch[1]; axisX = ch[2]
            // side photos: the body's own depth centre line at each anchor height
            sideZ = FloatArray(ys.size) { k -> sectionCentreZ(pos, nVerts, ys[k]) }
            if (debugPrint) println("BAKE proj ${v.kind} mirror=$mirror hipShift=$hipShift chain=" + ys.indices.joinToString { "%.3f->%.0f".format(ys[it], rows[it]) })
            if (parts != null) buildSegments(pos, nVerts, parts)
            if (idx != null) buildDepth(pos, nVerts, idx)
            buildRowFit(pos, nVerts, lm.topY)
        }

        private fun depthOf(x: Float, z: Float) = when (v.kind) { ViewKind.FRONT -> z; ViewKind.BACK -> -z; ViewKind.SIDE -> x * depthSign }

        /** Orthographic depth buffer of the posed avatar seen from this photo's camera (4 mm cells). */
        private fun buildDepth(pos: FloatArray, nVerts: Int, idx: IntArray) {
            val cell = DEPTH_CELL
            var u0 = Float.MAX_VALUE; var u1 = -Float.MAX_VALUE; var yMax = 0f
            for (i in 0 until nVerts) { val u = uOf(pos[i * 3], pos[i * 3 + 2]); u0 = min(u0, u); u1 = max(u1, u); yMax = max(yMax, pos[i * 3 + 1]) }
            dU0 = u0 - 2 * cell; dW = ((u1 - u0) / cell).toInt() + 5; dH = (yMax / cell).toInt() + 5
            val buf = FloatArray(dW * dH) { -Float.MAX_VALUE }
            val gx = FloatArray(nVerts); val gy = FloatArray(nVerts); val gd = FloatArray(nVerts)
            for (i in 0 until nVerts) {
                gx[i] = (uOf(pos[i * 3], pos[i * 3 + 2]) - dU0) / cell; gy[i] = pos[i * 3 + 1] / cell
                gd[i] = depthOf(pos[i * 3], pos[i * 3 + 2])
            }
            var t = 0
            while (t < idx.size) {
                val a = idx[t]; val b = idx[t + 1]; val c = idx[t + 2]; t += 3
                val den = (gy[b] - gy[c]) * (gx[a] - gx[c]) + (gx[c] - gx[b]) * (gy[a] - gy[c])
                if (abs(den) < 1e-9f) continue
                val x0 = max(0, floor(min(gx[a], min(gx[b], gx[c]))).toInt()); val x1 = min(dW - 1, floor(max(gx[a], max(gx[b], gx[c]))).toInt() + 1)
                val y0 = max(0, floor(min(gy[a], min(gy[b], gy[c]))).toInt()); val y1 = min(dH - 1, floor(max(gy[a], max(gy[b], gy[c]))).toInt() + 1)
                for (yy in y0..y1) for (xx in x0..x1) {
                    val fx = xx + 0.5f; val fy = yy + 0.5f
                    val l0 = ((gy[b] - gy[c]) * (fx - gx[c]) + (gx[c] - gx[b]) * (fy - gy[c])) / den
                    val l1 = ((gy[c] - gy[a]) * (fx - gx[c]) + (gx[a] - gx[c]) * (fy - gy[c])) / den
                    val l2 = 1f - l0 - l1
                    if (l0 < -0.01f || l1 < -0.01f || l2 < -0.01f) continue
                    val d = l0 * gd[a] + l1 * gd[b] + l2 * gd[c]
                    val o = yy * dW + xx
                    if (d > buf[o]) buf[o] = d
                }
            }
            depth = buf
        }

        /** False when another part of the body is in front of (x, y, z) as seen from this photo. */
        fun visible(x: Float, y: Float, z: Float): Boolean {
            val buf = depth ?: return true
            val xx = ((uOf(x, z) - dU0) / DEPTH_CELL).toInt(); val yy = (y / DEPTH_CELL).toInt()
            if (xx < 0 || yy < 0 || xx >= dW || yy >= dH) return true
            return depthOf(x, z) >= buf[yy * dW + xx] - DEPTH_TOL
        }

        /** Limb segments: avatar segment -> photo landmarks, with the photo's limb width measured from the mask. */
        private fun buildSegments(pos: FloatArray, nVerts: Int, parts: BodyParts) {
            // Which MediaPipe side feeds each avatar limb: by image position for front/back (the model often swaps
            // left/right labels on back views), the camera-near side for profiles (the far limb is hidden anyway).
            val armLmLeftIsHigh = v.lx[11] > v.lx[12]
            val legLmLeftIsHigh = v.lx[23] > v.lx[24]
            for (g in 1 until BodyParts.G) {
                val s = parts.seg[g] ?: continue
                val avatarLeft = BodyParts.isLeftSide(g)
                val high = if (BodyParts.isArm(g)) armLmLeftIsHigh else legLmLeftIsHigh
                val useLeft = when (v.kind) {
                    ViewKind.FRONT -> if (avatarLeft) high else !high
                    ViewKind.BACK -> if (avatarLeft) !high else high
                    ViewKind.SIDE -> v.nearLeft
                }
                val ids = BodyParts.landmarks(g, useLeft)
                val pax = v.lx[ids[0]]; val pay = v.ly[ids[0]] + if (g == BodyParts.TH_L || g == BodyParts.TH_R) hipShift else 0f
                val pbx = if (ids.size == 3) (v.lx[ids[1]] + v.lx[ids[2]]) / 2f else v.lx[ids[1]]
                val pby = if (ids.size == 3) (v.ly[ids[1]] + v.ly[ids[2]]) / 2f else v.ly[ids[1]]
                val ax = uOf(s[0], s[2]); val ay = -s[1]; val bx = uOf(s[3], s[5]); val by = -s[4]
                val kG = scaleOf((s[1] + s[4]) / 2f)
                val lenA = kotlin.math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
                val lenP = kotlin.math.sqrt((pbx - pax) * (pbx - pax) + (pby - pay) * (pby - pay))
                val stretch = if (lenA > 1e-4f) lenP / (lenA * kG) else 0f
                val isFoot = g == BodyParts.FOOT_L || g == BodyParts.FOOT_R
                val trans = isFoot || lenA < 0.04f || stretch !in 0.55f..1.7f
                // avatar limb radius (m) in this view: 85th percentile of the cross distance of the part's vertices
                val ds = ArrayList<Float>()
                val abx = bx - ax; val aby = by - ay
                for (i in 0 until nVerts) {
                    if (parts.weight(i, g) < 0.6f) continue
                    val qx = uOf(pos[i * 3], pos[i * 3 + 2]) - ax; val qy = -pos[i * 3 + 1] - ay
                    if (lenA > 1e-4f) {
                        val t = (qx * abx + qy * aby) / (lenA * lenA)
                        if (t < 0.15f || t > 0.85f) continue
                        ds.add(abs((qx * -aby + qy * abx) / lenA))
                    }
                }
                ds.sort()
                val r0 = if (ds.size > 10) ds[(ds.size * 0.85f).toInt()] else 0.05f
                val radius = if (g == BodyParts.HAND_L || g == BodyParts.HAND_R) max(r0, 0.055f) else r0
                var ratio = 1f; var off = 0f
                if (!trans && v.kind != ViewKind.SIDE && g != BodyParts.HAND_L && g != BodyParts.HAND_R) {
                    // measure the photo limb's width across the landmark line ONLY where it stands cleanly isolated
                    val nx = -(pby - pay) / lenP; val ny = (pbx - pax) / lenP
                    val half = radius * kG
                    val rs = ArrayList<Float>(); val os = ArrayList<Float>()
                    for (t in floatArrayOf(0.3f, 0.4f, 0.5f, 0.6f, 0.7f)) {
                        val cx = pax + t * (pbx - pax); val cy = pay + t * (pby - pay)
                        fun edge(sgn: Float): Float {
                            var k = 0f
                            while (k < 1.8f * half) {
                                val xx = (cx + sgn * k * nx).toInt(); val yy = (cy + sgn * k * ny).toInt()
                                if (xx < 0 || yy < 0 || xx >= v.w || yy >= v.h || v.mask[yy * v.w + xx].toInt() == 0) return k
                                k += 1f
                            }
                            return -1f
                        }
                        val dp = edge(1f); val dn = edge(-1f)
                        if (dp > 0f && dn > 0f) {
                            val r = (dp + dn) / (2f * half)
                            val o = (dp - dn) / 2f
                            if (r in 0.72f..1.32f && abs(o) < 0.35f * half) { rs.add(r); os.add(o) }
                        }
                    }
                    if (rs.size >= 2) {
                        rs.sort(); os.sort()
                        ratio = rs[rs.size / 2].coerceIn(0.75f, 1.30f)
                        off = os[os.size / 2].coerceIn(-0.25f * half, 0.25f * half)
                    }
                }
                val isUpperArm = g == BodyParts.UA_L || g == BodyParts.UA_R
                val refCol = run {
                    val cs = ArrayList<Int>()
                    val k0 = if (isUpperArm) 2 else 2
                    val k1 = if (isUpperArm) 4 else 8
                    for (k in k0..k1) {
                        val t = k / 10f
                        val xx = (pax + t * (pbx - pax)).toInt(); val yy = (pay + t * (pby - pay)).toInt()
                        if (xx in 0 until v.w && yy in 0 until v.h && v.mask[yy * v.w + xx].toInt() != 0) cs.add(v.px[yy * v.w + xx])
                    }
                    if (cs.size < 2) null else medianColor(cs)
                }
                segs[g] = SegMap(ax, ay, bx, by, pax, pay, pbx, pby, kG, kG * ratio, off, radius * kG * ratio, trans, refCol?.let { chroma(it) }, refCol ?: 0)
            }
        }

        /** True when (col, row) lies on one of the photo's arms (torso / leg texels must not sample it). */
        fun inArm(col: Float, row: Float, slack: Float = 1.1f, uaMinT: Float = 0f): Boolean {
            for (g in BodyParts.UA_L..BodyParts.HAND_R) {
                val s = segs[g] ?: continue
                val minT = if (g == BodyParts.UA_L || g == BodyParts.UA_R) uaMinT else 0f
                if (s.distTo(col, row, minT) < slack * s.radiusPx) return true
            }
            return false
        }

        /** For a texel that is mostly arm: is [c] the arm's own colour (its sleeve, sleeve-hem blend, or bare skin), not the shirt behind it? */
        fun armColourOk(
            c: Int, gw: FloatArray, skin: FloatArray, skinRgb: Int = 0,
            yM: Float = Float.NaN, sleeveEndY: Float = Float.NaN, sleeveless: Boolean = false,
        ): Boolean {
            val isSkin = skinLike(c, skin)
            val armSideL = gw[BodyParts.UA_L] + gw[BodyParts.FA_L] > gw[BodyParts.UA_R] + gw[BodyParts.FA_R]
            val uaIdx = if (armSideL) BodyParts.UA_L else BodyParts.UA_R
            val uaSeg = segs[uaIdx]
            // On a sleeved upper arm clearly above the cuff hem, reject neck skin / wall pixels projecting onto the sleeve deltoid.
            if (isSkin) {
                if (!sleeveless && !yM.isNaN() && !sleeveEndY.isNaN() && yM > sleeveEndY + 0.028f && gw[uaIdx] > 0.42f) {
                    val uRef = uaSeg?.ref
                    if (uRef != null && !chromaIsSkin(uRef, skin)) return false
                }
                return true
            }
            var best = -1; var bw = 0f
            for (g in BodyParts.UA_L..BodyParts.HAND_R) if (gw[g] > bw) { bw = gw[g]; best = g }
            val seg = if (best >= 0) segs[best] else null
            val ref = seg?.ref ?: return true
            if (sameClothFast(c, ref)) return true
            if (gw[uaIdx] > 0.18f && uaSeg != null) {
                val uRef = uaSeg.ref
                if (uRef != null && sameClothFast(c, uRef)) return true
                if (uaSeg.refRgb != 0 && skinRgb != 0 && distToSegmentRgb(c, uaSeg.refRgb, skinRgb) < 52f) return true
            }
            val refRgb = seg.refRgb
            return refRgb != 0 && skinRgb != 0 && distToSegmentRgb(c, refRgb, skinRgb) < 48f
        }

        /** Photo position of a texel blended over its body parts ([gw]: part weights at the texel). */
        fun projectParts(x: Float, y: Float, z: Float, gw: FloatArray, out: FloatArray, tmp: FloatArray) {
            var sx = 0f; var sy = 0f; var sw = 0f
            for (g in 0 until BodyParts.G) {
                val wg = gw[g]
                if (wg < 0.02f) continue
                val s = segs[g]
                if (s == null) project(x, y, z, tmp) else s.map(uOf(x, z), -y, tmp)
                sx += wg * tmp[0]; sy += wg * tmp[1]; sw += wg
            }
            if (sw <= 0f) { project(x, y, z, out); return }
            out[0] = sx / sw; out[1] = sy / sw
        }

        // --- per-height horizontal fit: the avatar's silhouette extent at each height is mapped onto the photo's
        // silhouette extent at the matching row, so avatar edges always land on photo edges (no collar on shoulders).
        private lateinit var fitOk: BooleanArray
        private lateinit var cMid: FloatArray
        private lateinit var uMid: FloatArray
        private lateinit var sx: FloatArray
        private lateinit var trimLo: FloatArray
        private lateinit var trimHi: FloatArray
        private lateinit var hasTrim: BooleanArray

        private fun uOf(x: Float, z: Float) = when (v.kind) { ViewKind.FRONT -> x; ViewKind.BACK -> -x; ViewKind.SIDE -> v.zSign * z }

        private fun buildRowFit(pos: FloatArray, nVerts: Int, topY: Float) {
            val bins = (topY * 100f).toInt() + 2
            val lo = FloatArray(bins) { Float.MAX_VALUE }; val hi = FloatArray(bins) { -Float.MAX_VALUE }
            for (i in 0 until nVerts) {
                // with body parts: the torso's own outline (arms and legs are mapped segment by segment)
                if (parts != null && parts.weight(i, BodyParts.TORSO) < 0.5f) continue
                val b = (pos[i * 3 + 1] * 100f).toInt().coerceIn(0, bins - 1)
                val u = uOf(pos[i * 3], pos[i * 3 + 2])
                if (u < lo[b]) lo[b] = u; if (u > hi[b]) hi[b] = u
            }
            fitOk = BooleanArray(bins); cMid = FloatArray(bins); uMid = FloatArray(bins); sx = FloatArray(bins)
            trimLo = FloatArray(bins); trimHi = FloatArray(bins); hasTrim = BooleanArray(bins)
            val raw = FloatArray(bins)
            val stopAtArms = parts != null && v.kind != ViewKind.SIDE
            for (b in 0 until bins) {
                val y = (b + 0.5f) / 100f
                val row = rowOf(y).toInt()
                if (hi[b] < lo[b] || row < 0 || row >= v.h) continue
                var cl = -1; var cr = -1
                val c0 = lerp(axisX, y).toInt()
                if (parts != null && c0 in 0 until v.w && v.mask[row * v.w + c0].toInt() != 0) {
                    // the contiguous body run around the body's centre line, stopping where an arm lies on the body
                    fun free(x: Int) = v.mask[row * v.w + x].toInt() != 0 && !(stopAtArms && inArm(x + 0.5f, row + 0.5f, 1f, 0.62f))
                    cl = c0; while (cl > 0 && free(cl - 1)) cl--
                    cr = c0; while (cr < v.w - 1 && free(cr + 1)) cr++
                } else for (x in 0 until v.w) if (v.mask[row * v.w + x].toInt() != 0) { if (cl < 0) cl = x; cr = x }
                if (cl < 0 || cr - cl < 4 || hi[b] - lo[b] < 0.02f) continue
                val uni = scaleOf(y)
                if (v.kind == ViewKind.SIDE && y < shoulderY + 0.05f) {
                    if (clothHint != null && skinHint != null && y >= 0.55f * shoulderY) {
                        val tBin = (y * 50f).toInt().coerceIn(0, clothHint.size - 1)
                        val ref = clothHint[tBin] ?: (if (y >= shoulderY - 0.28f) clothHint.lastOrNull { it != null } else null)
                        if (ref != null && ref[3] > 140f && !chromaIsSkin(ref, skinHint)) {
                            val refSpread = max(ref[0], max(ref[1], ref[2])) - min(ref[0], min(ref[1], ref[2]))
                            val dcTol = if (refSpread < 0.045f) 0.042f else 0.055f
                            val maxTrim = ((cr - cl) * 0.38f).toInt()
                            var tR = 0
                            while (tR < maxTrim && cr - cl > 10) {
                                val k = chroma(px[row * v.w + cr])
                                val dc = abs(k[0] - ref[0]) + abs(k[1] - ref[1]) + abs(k[2] - ref[2])
                                if (chromaIsSkin(k, skinHint) || dc <= dcTol) break
                                cr--; tR++; hasTrim[b] = true
                            }
                            var tL = 0
                            while (tL < maxTrim && cr - cl > 10) {
                                val k = chroma(px[row * v.w + cl])
                                val dc = abs(k[0] - ref[0]) + abs(k[1] - ref[1]) + abs(k[2] - ref[2])
                                if (chromaIsSkin(k, skinHint) || dc <= dcTol) break
                                cl++; tL++; hasTrim[b] = true
                            }
                            if (hasTrim[b]) { cl += 1; cr -= 1; trimLo[b] = cl.toFloat(); trimHi[b] = cr.toFloat() }
                        }
                    }
                    val expSpanPx = (hi[b] - lo[b]) * uni
                    if (cr - cl + 1f > 1.14f * expSpanPx) {
                        val expMid = c0 + v.zSign * ((lo[b] + hi[b]) * 0.5f - lerp(sideZ, y)) * uni
                        val half = 0.54f * expSpanPx
                        val nCl = max(cl.toFloat(), expMid - half).toInt()
                        val nCr = min(cr.toFloat(), expMid + half).toInt()
                        if (nCr - nCl >= 6) {
                            cl = nCl; cr = nCr
                            hasTrim[b] = true; trimLo[b] = cl.toFloat(); trimHi[b] = cr.toFloat()
                        }
                    }
                }
                val maxSpanPx = if (v.kind != ViewKind.SIDE && y < shoulderY) {
                    1.38f * max(abs(v.lx[11] - v.lx[12]), abs(v.lx[23] - v.lx[24]))
                } else Float.MAX_VALUE
                if (v.kind != ViewKind.SIDE && cr - cl + 1f > maxSpanPx && c0 >= 0) {
                    val halfMax = (maxSpanPx * 0.5f).toInt()
                    cl = max(cl, c0 - halfMax); cr = min(cr, c0 + halfMax)
                }
                val ratio = ((cr - cl + 1f) / (hi[b] - lo[b])) / uni
                raw[b] = (ratio.coerceIn(0.84f, 1.22f)) * uni
                cMid[b] = (cl + cr + 1f) / 2f; uMid[b] = (lo[b] + hi[b]) / 2f
                fitOk[b] = true
            }
            // The mapping is col = a + b*u. Median-filter b (rejects odd rows: hands, collar gaps) and then average both
            // a and b along the height so neighbouring rows never jump (no horizontal streaks in the texture).
            val bMed = FloatArray(bins)
            for (b in 0 until bins) {
                if (!fitOk[b]) continue
                val w = ArrayList<Float>()
                for (k in max(0, b - 6)..min(bins - 1, b + 6)) if (fitOk[k]) w.add(raw[k])
                w.sort(); bMed[b] = w[w.size / 2]
            }
            val aOut = FloatArray(bins); val bOut = FloatArray(bins)
            for (b in 0 until bins) {
                if (!fitOk[b]) continue
                var sb = 0f; var n = 0
                for (k in max(0, b - 8)..min(bins - 1, b + 8)) if (fitOk[k]) { sb += bMed[k]; n++ }
                bOut[b] = sb / n
                // offset: average the photo column of the avatar's own middle line under the smoothed scale
                var sc = 0f
                for (k in max(0, b - 8)..min(bins - 1, b + 8)) if (fitOk[k]) sc += cMid[k] - uMid[k] * bOut[b]
                aOut[b] = sc / n
            }
            for (b in 0 until bins) if (fitOk[b]) { sx[b] = bOut[b]; cMid[b] = aOut[b]; uMid[b] = 0f }
        }

        fun rowOf(y: Float): Float {
            if (ys.size < 2) return rows.firstOrNull() ?: 0f
            val k = segment(y)
            val t = (y - ys[k]) / (ys[k + 1] - ys[k])
            return rows[k] + (rows[k + 1] - rows[k]) * t
        }

        fun scaleOf(y: Float): Float {
            if (ys.size < 2) return 1f
            val k = segment(y)
            return abs((rows[k + 1] - rows[k]) / (ys[k + 1] - ys[k]))
        }

        private fun segment(y: Float): Int {
            var k = 0
            while (k < ys.size - 2 && y > ys[k + 1]) k++
            return k
        }

        private fun lerp(arr: FloatArray, y: Float): Float {
            if (ys.size < 2) return arr.firstOrNull() ?: 0f
            val k = segment(y)
            val t = ((y - ys[k]) / (ys[k + 1] - ys[k])).coerceIn(-0.5f, 1.5f)
            return arr[k] + (arr[k + 1] - arr[k]) * t
        }

        /** Photo (col, row) of avatar point (x, y, z). */
        fun project(x: Float, y: Float, z: Float, out: FloatArray) {
            val bin = (y * 100f).toInt()
            if (bin >= 0 && bin < fitOk.size && fitOk[bin]) {
                out[0] = cMid[bin] + (uOf(x, z) - uMid[bin]) * sx[bin]
                out[1] = rowOf(y)
                return
            }
            val s = scaleOf(y)
            val c = lerp(axisX, y)
            out[0] = when (v.kind) {
                ViewKind.FRONT -> c + x * s
                ViewKind.BACK -> c - x * s
                ViewKind.SIDE -> c + v.zSign * (z - lerp(sideZ, y)) * s
            }
            out[1] = rowOf(y)
        }

        /** True when [col] falls outside the trimmed side-view torso silhouette (mask ballooned onto a wall). */
        fun outsideSideTrim(y: Float, col: Float): Boolean {
            val b = (y * 100f).toInt()
            if (b !in hasTrim.indices || !hasTrim[b]) return false
            return col < trimLo[b] || col > trimHi[b]
        }

        /** How squarely the camera sees a surface with normal (nx, ny, nz). */
        fun facing(nx: Float, nz: Float): Float = when (v.kind) {
            ViewKind.FRONT -> nz
            ViewKind.BACK -> -nz
            ViewKind.SIDE -> nx * (if (v.nearLeft != mirror) 1f else -1f)
        }
    }

    fun bake(
        pos: FloatArray, nrm: FloatArray, uv: FloatArray, idx: IntArray,
        lm: AvatarLandmarks, views: PhotoViews, skin: Int, size: Int = SIZE, face: FaceProjection? = null, shoe: Int = 0,
        handWeight: FloatArray? = null, parts: BodyParts? = null, frontHairlineDy: Float = 0.056f,
    ): IntArray {
        val nVerts = nrm.size / 3
        val occlusionOk = if (parts != null) idx else null
        val hipRows = HashMap<ViewKind, Float>()
        if (parts != null) for (v in views.all) if (v.kind != ViewKind.FRONT) hipRows[v.kind] = runCatching { registerHip(views.front, v, lm) }.getOrDefault(Float.NaN)
        val skinChroma = skinRef(skin)
        val hairCol = sampleHairColor(views, skinChroma, lm)
        val hairLab = DoubleArray(3).also { ColorMath.argbToLab(hairCol, it) }
        val faceGain = if (face != null) computeFaceGain(face, views.front, skin) else null
        val faceCheekL = if (face != null) sampleFaceCheekL(face) else skinChroma[4]
        val occl = occlusionOk
        val frontRaw = Projector(views.front, lm, pos, nVerts, false, occl, parts, Float.NaN)
        val frontArmBare = BooleanArray(BodyParts.G)
        val frontSleeveEndY = FloatArray(BodyParts.G) { Float.NaN }
        if (parts != null) {
            for (g in intArrayOf(BodyParts.FA_L, BodyParts.FA_R)) frontArmBare[g] = frontRaw.limbPartIsSkin(g, 0.25f, 0.72f, skinChroma)
            for (g in intArrayOf(BodyParts.UA_L, BodyParts.UA_R)) {
                val fa = if (g == BodyParts.UA_L) BodyParts.FA_L else BodyParts.FA_R
                frontSleeveEndY[g] = frontRaw.sleeveEndY(g, skinChroma)
                frontArmBare[g] = frontRaw.limbPartIsSkin(g, 0.65f, 0.88f, skinChroma) ||
                    (!frontSleeveEndY[g].isNaN() && frontArmBare[fa])
            }
            val sL = frontSleeveEndY[BodyParts.UA_L]; val sR = frontSleeveEndY[BodyParts.UA_R]
            if (!sL.isNaN() && !sR.isNaN() && abs(sL - sR) < 0.07f) {
                val sAvg = (sL + sR) * 0.5f
                frontSleeveEndY[BodyParts.UA_L] = 0.65f * sAvg + 0.35f * sL
                frontSleeveEndY[BodyParts.UA_R] = 0.65f * sAvg + 0.35f * sR
            }
        }
        val frontHeadClipped = isTopHeadClipped(views.front)
        val hasCrownFallback = views.all.any { it.kind != ViewKind.FRONT && !isTopHeadClipped(it) }
        val sleeveless = frontArmBare[BodyParts.UA_L] && frontArmBare[BodyParts.UA_R] &&
            frontRaw.limbPartIsSkin(BodyParts.UA_L, 0.15f, 0.35f, skinChroma)
        val torsoBins = ((lm.shoulderY * 50f).toInt() + 2).coerceAtLeast(2)
        val frontTorsoIsCloth = BooleanArray(torsoBins)
        val frontTorsoCloth = arrayOfNulls<FloatArray>(torsoBins)
        val frontSideCloth = arrayOfNulls<FloatArray>(torsoBins)
        val frontLegCloth = arrayOfNulls<FloatArray>(torsoBins)
        for (b in 0 until torsoBins) {
            val y = (b + 0.5f) / 50f
            val c = frontRaw.centerClothAt(y)
            if (c != null && !chromaIsSkin(c, skinChroma)) {
                frontTorsoIsCloth[b] = true
                frontTorsoCloth[b] = c
            }
            val sc = frontRaw.sideClothAt(y)
            if (sc != null && !chromaIsSkin(sc, skinChroma)) {
                frontSideCloth[b] = sc
            }
            val lc = frontRaw.legClothAt(y, lm.hipY, lm.kneeY, lm.ankleY)
            if (lc != null && !chromaIsSkin(lc, skinChroma)) {
                frontLegCloth[b] = lc
            }
        }
        // Clear isolated below-knee shadow spikes: shorts/skirts never restart on bare knees after a bare thigh gap
        // (full trousers have no multi-bin bare gap above the knee).
        val hipBin = ((lm.hipY * 50f).toInt()).coerceIn(0, torsoBins - 1)
        val kneeClearBin = (((lm.kneeY + 0.10f) * 50f).toInt()).coerceIn(0, hipBin)
        run {
            var nullRun = 0
            for (b in hipBin downTo 0) {
                if (frontLegCloth[b] == null) nullRun++ else nullRun = 0
                if (nullRun >= 2 && b <= kneeClearBin) {
                    for (k in b downTo 0) frontLegCloth[k] = null
                    break
                }
            }
        }
        val lowerMinBin = (((lm.ankleY + 0.10f) * 50f).toInt()).coerceIn(0, hipBin)
        val isShortLegGarment = (lowerMinBin..((lm.kneeY * 50f).toInt().coerceIn(lowerMinBin, hipBin))).count { frontLegCloth[it] == null } >= 3
        val chestClothRef = ((lm.shoulderY - 0.30f) * 50f).toInt().coerceIn(0, torsoBins - 1).let { b0 ->
            val b1 = ((lm.shoulderY - 0.14f) * 50f).toInt().coerceIn(b0, torsoBins - 1)
            (b0..b1).firstNotNullOfOrNull { frontSideCloth[it] ?: frontTorsoCloth[it] }
        }
        if (debugPrint) println(
            "BAKE armBare L_ua=${frontArmBare[BodyParts.UA_L]} sEndL=${frontSleeveEndY[BodyParts.UA_L]} " +
                "R_ua=${frontArmBare[BodyParts.UA_R]} sEndR=${frontSleeveEndY[BodyParts.UA_R]} sleeveless=$sleeveless"
        )
        // The side photo also serves the far side of the body (mirror symmetry: its mapping only depends on depth z).
        val projectors = views.all.filter { debugOnly == null || it.kind == debugOnly }.flatMap { v ->
            when (v.kind) {
                ViewKind.FRONT -> listOf(frontRaw)
                ViewKind.SIDE -> listOf(
                    Projector(v, lm, pos, nVerts, false, occl, parts, hipRows[v.kind] ?: Float.NaN, frontTorsoCloth, skinChroma),
                    Projector(v, lm, pos, nVerts, true, occl, parts, hipRows[v.kind] ?: Float.NaN, frontTorsoCloth, skinChroma),
                )
                ViewKind.BACK -> listOf(Projector(v, lm, pos, nVerts, false, occl, parts, hipRows[v.kind] ?: Float.NaN, frontTorsoCloth, skinChroma))
            }
        }
        val hairLuma = (((hairCol shr 16) and 0xFF) + ((hairCol shr 8) and 0xFF) + (hairCol and 0xFF)) / 3f
        val gw = FloatArray(BodyParts.G)
        val srcW = if (debugPrint) FloatArray(size * size * 4) else null
        val tmp = FloatArray(2)
        val n = size * size
        val accR = FloatArray(n); val accG = FloatArray(n); val accB = FloatArray(n); val accW = FloatArray(n)
        val covered = BooleanArray(n)
        // Semantic body class of each texel so hole-filling never bleeds neck skin onto shoulders or black sleeves onto wrists.
        // 0 face/neck skin, 1 torso, 2 upper arm bare, 3 forearm, 4 hand, 5 thigh, 6 shin/foot, 7 scalp hair, 8 sleeve
        val cls = if (parts != null) ByteArray(n) else null
        val xSide = if (parts != null) ByteArray(n) else null   // -1 right (-X), 0 torso/head, +1 left (+X)
        val foot = ByteArray(n)   // 0..255: how much of a texel belongs to the sole / toes (y < 8 cm)
        val yTex = ShortArray(n)  // texel height in mm
        val headFrame = estimateHeadCenter(pos, nVerts, lm)
        val headCx = headFrame[0]; val headCz = headFrame[1]
        val xy = FloatArray(2)
        val eps = -0.0015f

        var t = 0
        while (t < idx.size) {
            val ia = idx[t]; val ib = idx[t + 1]; val ic = idx[t + 2]; t += 3
            val ax = uv[ia * 2] * size; val ay = (1f - uv[ia * 2 + 1]) * size
            val bx = uv[ib * 2] * size; val by = (1f - uv[ib * 2 + 1]) * size
            val cx = uv[ic * 2] * size; val cy = (1f - uv[ic * 2 + 1]) * size
            val den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
            if (abs(den) < 1e-9f) continue
            val inv = 1f / den
            val x0 = max(0, floor(min(ax, min(bx, cx))).toInt()); val x1 = min(size - 1, floor(max(ax, max(bx, cx))).toInt() + 1)
            val y0 = max(0, floor(min(ay, min(by, cy))).toInt()); val y1 = min(size - 1, floor(max(ay, max(by, cy))).toInt() + 1)
            for (py in y0..y1) for (px in x0..x1) {
                val fx = px + 0.5f; val fy = py + 0.5f
                val l0 = ((by - cy) * (fx - cx) + (cx - bx) * (fy - cy)) * inv
                val l1 = ((cy - ay) * (fx - cx) + (ax - cx) * (fy - cy)) * inv
                val l2 = 1f - l0 - l1
                if (l0 < eps || l1 < eps || l2 < eps) continue
                val o = py * size + px
                covered[o] = true
                val x = l0 * pos[ia * 3] + l1 * pos[ib * 3] + l2 * pos[ic * 3]
                val y = l0 * pos[ia * 3 + 1] + l1 * pos[ib * 3 + 1] + l2 * pos[ic * 3 + 1]
                val z = l0 * pos[ia * 3 + 2] + l1 * pos[ib * 3 + 2] + l2 * pos[ic * 3 + 2]
                run {
                    val isForefoot = z > 0.075f
                    val shoeTop = if (isForefoot) 0.060f else min(0.044f, max(0.032f, lm.ankleY * 0.56f))
                    val shoeBot = if (isForefoot) 0.042f else shoeTop * 0.55f
                    val f = ((shoeTop - y) / max(0.014f, shoeTop - shoeBot)).coerceIn(0f, 1f)
                    foot[o] = (f * 255f).toInt().toByte()
                }
                val nx = l0 * nrm[ia * 3] + l1 * nrm[ib * 3] + l2 * nrm[ic * 3]
                val nz = l0 * nrm[ia * 3 + 2] + l1 * nrm[ib * 3 + 2] + l2 * nrm[ic * 3 + 2]
                val ny = l0 * nrm[ia * 3 + 1] + l1 * nrm[ib * 3 + 1] + l2 * nrm[ic * 3 + 1]
                yTex[o] = (y * 1000f).toInt().coerceIn(0, 32000).toShort()
                val hw = if (handWeight != null) l0 * handWeight[ia] + l1 * handWeight[ib] + l2 * handWeight[ic] else 1f
                val isFootArea = y < lm.ankleY + 0.045f
                val isShoulderTop = y in (lm.shoulderY - 0.065f)..(lm.shoulderY + 0.145f)
                val isHeadCrown = !lm.eyeY.isNaN() && y > lm.eyeY + 0.025f
                val isHairZone = !lm.eyeY.isNaN() && isScalpHairZone(x, y, z, headCx, headCz, lm.eyeY, frontHairlineDy)
                val isEar = !lm.eyeY.isNaN() && abs(x - headCx) > 0.068f && run {
                    val uE = (y - (lm.eyeY - 0.018f)) / 0.026f
                    val vE = (z - headCz) / 0.022f
                    uE * uE + vE * vE < 1f
                }
                // Keep crown hair trustable (>= 0.34f) so FRONT/BACK/SIDE photos paint the skull dome instead of leaving bald patches.
                val upTrust = when {
                    isFootArea || isShoulderTop -> 1f
                    isHeadCrown -> 1f - ((ny - 0.38f) / 0.62f).coerceIn(0f, 0.66f)
                    else -> 1f - ((ny - 0.35f) / 0.4f).coerceIn(0f, 1f)
                }
                if (face != null && nz > 0.16f && y > face.minY && !isHairZone) {
                    val hairFade = if (lm.eyeY.isNaN()) 1f else {
                        val xF = ((x - headCx) / 0.072f).coerceIn(-1.2f, 1.2f)
                        val archTop = lm.eyeY + min(frontHairlineDy - 0.006f, 0.048f) - 0.002f - 0.010f * xF * xF
                        ((archTop - y) / 0.016f).coerceIn(0f, 1f)
                    }
                    if (hairFade > 0f) {
                        val fcx = face.m[0] * x + face.m[1] * y + face.m[2]
                        val fcy = face.m[3] * x + face.m[4] * y + face.m[5]
                        val ex = fcx / 0.66f; val ey = (fcy + 0.04f) / 0.72f
                        val e = kotlin.math.sqrt(ex * ex + ey * ey)
                        val k = ((0.94f - e) / 0.34f).coerceIn(0f, 1f)
                        if (k > 0f) {
                            val tx = (fcx - face.cx0) / (face.cx1 - face.cx0) * face.tileW
                            val ty = (face.cy1 - fcy) / (face.cy1 - face.cy0) * face.tileH
                            if (tx >= 0f && ty >= 0f && tx < face.tileW - 1f && ty < face.tileH - 1f) {
                                val rawC = bilinearTile(face, tx, ty)
                                val c = if (faceGain != null) applyGain(rawC, faceGain) else rawC
                                val ky = ((y - face.minY) / 0.04f).coerceIn(0f, 1f)
                                val nr = ((nz - 0.16f) / 0.50f).coerceIn(0f, 1f)
                                val w = 10f * hairFade * k * k * (3f - 2f * k) * nr * nr * (3f - 2f * nr) * ky * ky * (3f - 2f * ky)
                                accR[o] += ((c shr 16) and 0xFF) * w; accG[o] += ((c shr 8) and 0xFF) * w; accB[o] += (c and 0xFF) * w; accW[o] += w
                            }
                        }
                    }
                }
                var armW = 0f; var handW = 0f; var uaW = 0f; var faW = 0f; var thW = 0f; var shW = 0f; var legW = 0f
                val isTorsoBody: Boolean
                val tBin = (y * 50f).toInt().coerceIn(0, torsoBins - 1)
                if (parts != null) {
                    for (g in 0 until BodyParts.G) gw[g] = l0 * parts.w[ia * BodyParts.G + g] + l1 * parts.w[ib * BodyParts.G + g] + l2 * parts.w[ic * BodyParts.G + g]
                    uaW = gw[BodyParts.UA_L] + gw[BodyParts.UA_R]
                    faW = gw[BodyParts.FA_L] + gw[BodyParts.FA_R]
                    handW = gw[BodyParts.HAND_L] + gw[BodyParts.HAND_R]
                    armW = uaW + faW + handW
                    thW = gw[BodyParts.TH_L] + gw[BodyParts.TH_R]
                    shW = gw[BodyParts.SH_L] + gw[BodyParts.SH_R] + gw[BodyParts.FOOT_L] + gw[BodyParts.FOOT_R]
                    legW = thW + shW
                    val armIdx = if (x >= 0f) BodyParts.UA_L else BodyParts.UA_R
                    val uaEnd = frontSleeveEndY[armIdx]
                    val inHighWaistLeg = armW < 0.35f && (
                        (y <= lm.hipY + 0.08f && (thW > 0.06f || frontLegCloth[tBin] != null)) ||
                        (y <= lm.hipY + 0.13f && frontLegCloth[tBin] != null && frontTorsoCloth[tBin] == null)
                    )
                    val neckTop = lm.shoulderY + 0.125f
                    val collarBase = lm.shoulderY + if (z <= -0.01f) 0.095f else 0.072f
                    val tNeck = (x / 0.082f).let { it * it }.coerceIn(0f, 1f)
                    val neckCutY = collarBase + (neckTop - collarBase) * tNeck
                    cls!![o] = when {
                        armW > 0.5f -> when {
                            handW >= uaW && handW >= faW && hw > 0.65f -> 4
                            !sleeveless && (uaW >= faW || (!uaEnd.isNaN() && y >= uaEnd - 0.004f)) &&
                                (uaEnd.isNaN() || y >= uaEnd - 0.004f) -> 8
                            faW >= uaW || handW >= uaW -> 3
                            else -> 2
                        }
                        legW > 0.5f || inHighWaistLeg || (legW > 0.28f && y < lm.hipY) -> if (thW >= shW || legW <= 0.5f) 5 else 6
                        isHairZone -> 7
                        // Neck / head skin only inside the neck column (or up in the head); the trapezius / shoulder top is garment.
                        y > neckCutY && ((if (z < -0.01f) abs(x - headCx) < 0.056f else abs(x - headCx) < 0.068f) || y > lm.shoulderY + 0.165f) -> 0
                        y > neckCutY && armW > 0.35f && !sleeveless -> 8
                        else -> 1
                    }
                    xSide!![o] = if (armW > 0.5f || legW > 0.28f || inHighWaistLeg) (if (x >= 0f) 1 else -1).toByte() else 0
                }
                isTorsoBody = parts != null && armW < 0.30f && legW < 0.30f && y <= lm.shoulderY + 0.02f
                val torsoClothedRow = isTorsoBody && frontTorsoIsCloth[tBin]
                for (p in projectors) {
                    var f = p.facing(nx, nz)
                    if (isFootArea && p.v.kind == ViewKind.FRONT && ny > 0.1f) {
                        f = max(f, nz * 0.7f + ny * 0.65f)
                    } else if (y in (lm.shoulderY - 0.02f)..(lm.shoulderY + 0.145f) && ny > 0.2f && p.v.kind != ViewKind.SIDE) {
                        val fz = if (p.v.kind == ViewKind.FRONT) nz else -nz
                        f = max(f, fz * 0.65f + ny * 0.75f)
                    } else if (isHeadCrown && ny > 0.15f) {
                        f = when (p.v.kind) {
                            ViewKind.FRONT -> max(f, nz * 0.85f + ny * 0.52f)
                            ViewKind.BACK -> max(f, -nz * 0.78f + ny * 0.62f)
                            ViewKind.SIDE -> max(f, (nx * (if (p.v.nearLeft != p.mirror) 1f else -1f)) * 0.78f + ny * 0.52f)
                        }
                    }
                    // Let FRONT win the face & cheeks while allowing SIDE to seamlessly cover the 3/4 temporal fossa up to nz <= 0.36.
                    // SIDE never paints over the front / 3-4 cheek or jawline (that caused vertical streaks): fade out by nz = 0.28.
                    if (p.v.kind == ViewKind.SIDE && y > lm.shoulderY + 0.12f) {
                        val nzCut = 0.04f
                        if (nz > nzCut) {
                            val tSide = 1f - ((nz - nzCut) / 0.38f).coerceIn(0f, 1f)
                            f *= tSide
                        }
                    }
                    // If a clipped FRONT photo lacks top-of-head hair while SIDE/BACK have it, let crown views dominate above forehead.
                    if (frontHeadClipped && hasCrownFallback && p.v.kind == ViewKind.FRONT && !lm.eyeY.isNaN() && y > lm.eyeY + 0.056f) {
                        f *= 1f - ((y - (lm.eyeY + 0.056f)) / 0.020f).coerceIn(0f, 1f)
                    }
                    if (f <= 0.10f) continue
                    if (parts != null) {
                        if (!(isEar && p.v.kind == ViewKind.SIDE) && !p.visible(x, y, z)) continue
                        p.projectParts(x, y, z, gw, xy, tmp)
                    } else p.project(x, y, z, xy)
                    var col = xy[0]; var row = xy[1]
                    var ci = col.toInt(); var ri = row.toInt()
                    if (ci < 0 || ri < 0 || ci >= p.v.w || ri >= p.v.h) continue
                    var d = p.dist[ri * p.v.w + ci]
                    var snappedShoulder = false
                    var snapEdge = 1f
                    var shoulderSnap = false
                    // If shoulder-top projection overshoots above or lands right on the upper shoulder rim, snap down into the shoulder mask.
                    if (d < 4 && p.v.kind != ViewKind.SIDE && faW < 0.2f && handW < 0.1f && y > lm.shoulderY && y < lm.shoulderY + 0.155f && abs(x) >= 0.045f) {
                        for (step in 1..28) {
                            val nr = ri + step
                            if (nr >= p.v.h) break
                            val nd = p.dist[nr * p.v.w + ci]
                            if (nd >= 8) {
                                ri = nr; row = nr + 0.5f; d = nd; snappedShoulder = true; shoulderSnap = true
                                snapEdge = (nd / 8f).coerceIn(0.15f, 0.75f)
                                break
                            }
                        }
                    } else if (d < 3 && isHeadCrown && ny > 0.35f && !(frontHeadClipped && p.v.kind == ViewKind.FRONT)) {
                        // Top-of-skull dome vertices often project near or just above the top hair outline; snap slightly downward inside the hair mask.
                        for (step in 1..24) {
                            val nr = ri + step
                            if (nr >= p.v.h) break
                            val nd = p.dist[nr * p.v.w + ci]
                            if (nd >= 4) { ri = nr; row = nr + 0.5f; d = nd; snappedShoulder = true; break }
                        }
                    }
                    if (d <= 0) continue
                    // Right at the FRONT top mask rim a background shelf can leak in: let BACK/SIDE or deeper FRONT pixels win.
                    if (isHeadCrown && ny > 0.50f && p.v.kind == ViewKind.FRONT && d < 5 && views.all.size > 1) continue
                    if (p.v.kind == ViewKind.SIDE && y > lm.shoulderY + 0.12f && nz > -0.1f && d < 3) continue
                    if (p.v.kind == ViewKind.SIDE && armW < 0.30f && legW < 0.30f && p.outsideSideTrim(y, col)) continue
                    val uaMinT = if (p.v.kind == ViewKind.SIDE && !sleeveless && y < lm.shoulderY - 0.06f) 0.08f else if (p.v.kind == ViewKind.SIDE) 0.14f else 0.62f
                    val armSlack = when {
                        p.v.kind == ViewKind.SIDE -> 1.58f
                        else -> 1.00f
                    }
                    if (parts != null && armW < 0.22f && y < lm.shoulderY + 0.03f && p.inArm(col, row, armSlack, uaMinT)) {
                        // On FRONT legs, keep confirmed matching trouser/legging pixels instead of carving craters beside hanging arms.
                        val isFrontLeg = p.v.kind == ViewKind.FRONT && (cls!![o].toInt() in 5..6)
                        val rLeg = if (isFrontLeg) frontLegCloth[tBin] else null
                        val cArmChk = if (rLeg != null) bilinear(p.px, p.v.w, p.v.h, col - 0.5f, row - 0.5f) else 0
                        if (rLeg == null || skinLike(cArmChk, skinChroma) || !matchesClothFast(cArmChk, rLeg) || p.handZoneDist(col, row) < 0.75f) continue
                    }
                    val srcBuf = if (isEar) p.v.px else p.px
                    var c = bilinear(srcBuf, p.v.w, p.v.h, col - 0.5f, row - 0.5f)
                    if (isEar) c = softenDarkEar(c, skin, hairLab, skinChroma)
                    val isLegCls = parts != null && cls!![o].toInt() in 5..6
                    // Exact row only: neighbouring bins would bleed shorts cloth down over bare knees.
                    val rLeg = if (isLegCls) frontLegCloth[tBin] else null
                    val matchedFrontLeg = p.v.kind == ViewKind.FRONT && rLeg != null && !skinLike(c, skinChroma) && matchesClothFast(c, rLeg)
                    val borderScale = if (parts != null && d <= 2 && armW < 0.5f && !isFootArea && !matchedFrontLeg &&
                        !(isShoulderTop && y > lm.shoulderY - 0.02f && !skinLike(c, skinChroma))) 0.15f else 1f
                    // A shoulder-rim snap that landed on skin / background beside a clothed chest would tear a skin hole in the garment.
                    if (shoulderSnap && chestClothRef != null && !chromaIsSkin(chestClothRef, skinChroma) &&
                        (torsoClothedRow || y in (lm.shoulderY - 0.04f)..(lm.shoulderY + 0.145f)) &&
                        ((skinLike(c, skinChroma) && abs(x) >= 0.075f) || d < 4)) continue
                    // Neck skin projected onto a sleeved shoulder / trapezius, or hair draping over the outer shoulder cap in FRONT, is rejected.
                    if (!sleeveless && chestClothRef != null && !chromaIsSkin(chestClothRef, skinChroma) &&
                        y in (lm.shoulderY - 0.035f)..(lm.shoulderY + 0.155f) && !matchesClothFast(c, chestClothRef)) {
                        val outerShoulder = abs(x - headCx) >= 0.105f && (z > -0.15f || abs(x - headCx) >= 0.125f)
                        if (abs(x - headCx) >= 0.090f && skinLike(c, skinChroma)) continue
                        // Outer shoulder caps (texels matching the shirt colour are always kept): reject skin / hair / background in ALL views.
                        if (outerShoulder && (d < 5 || ColorMath.deltaE(ColorMath.argbToLab(c), hairLab) < 42.0)) continue
                        if (p.v.kind == ViewKind.FRONT && abs(x - headCx) >= 0.115f &&
                            ColorMath.deltaE(ColorMath.argbToLab(c), hairLab) < 20.0) continue
                    }
                    val edge = if (shoulderSnap) snapEdge else if (snappedShoulder) 1f else if (matchedFrontLeg && d >= 2) max(0.55f, (d / 6f).coerceIn(0.05f, 1f)) else (d / 6f).coerceIn(0.05f, 1f) * borderScale
                    val w0 = ((f - 0.10f) / 0.90f).coerceIn(0f, 1f)
                    val w = w0 * w0 * edge * upTrust
                    if (w <= 0f) continue
                    // Drop dark background halo pixels along outer forearm / calf edges before sharpen contrast shows as a black line.
                    if (parts != null && armW > 0.55f && cls!![o].toInt() in 2..3 && d <= 3 && p.v.kind != ViewKind.SIDE) {
                        val l = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3f
                        if (d <= 1 || l < skinChroma[3] * 0.58f) continue
                    }
                    // A hand/cuff in front of the torso/thigh must not paint skin onto shorts/trousers (never erode dark suit jackets).
                    if (armW < 0.30f) {
                        val hd = p.handZoneDist(col, row)
                        if (p.v.kind == ViewKind.SIDE && hd < 1.65f && y < lm.shoulderY - 0.05f) continue
                        if ((hd < 1.38f && skinLike(c, skinChroma)) || hd < 0.52f) continue
                    }
                    // Inner-thigh background studio-screen pocket filter (e.g. green screen between upper thighs).
                    if (parts != null && d <= 6 && legW > 0.5f && abs(x) < 0.11f && p.v.kind == ViewKind.FRONT && !skinLike(c, skinChroma)) {
                        val bgX = if (p.v.mask[ri * p.v.w + 4].toInt() == 0) 4 else if (p.v.mask[ri * p.v.w + p.v.w - 5].toInt() == 0) p.v.w - 5 else -1
                        if (bgX >= 0) {
                            val bgC = p.px[ri * p.v.w + bgX]
                            val bgK = chroma(bgC)
                            val bgSpread = max(bgK[0], max(bgK[1], bgK[2])) - min(bgK[0], min(bgK[1], bgK[2]))
                            val ck = chroma(c)
                            val bgDc = abs(ck[0] - bgK[0]) + abs(ck[1] - bgK[1]) + abs(ck[2] - bgK[2])
                            if (bgSpread > 0.05f && (bgDc < 0.08f || distToSegmentRgb(c, bgC, bgC) < 42f)) continue
                        }
                    }
                    // On SIDE view (or torso/leg garment boundaries), reject sleeve/skin pixels falling onto a differently coloured garment.
                    fun matchesCloth(ref: FloatArray): Boolean = matchesClothFast(c, ref)
                    if (parts != null && armW < 0.30f && y in (lm.ankleY + 0.04f)..(lm.shoulderY - 0.02f)) {
                        val lowerBody = isLegCls || legW > 0.30f || y < lm.hipY + 0.08f
                        if (lowerBody && (p.v.kind == ViewKind.SIDE || (isLegCls && (abs(x) > 0.125f || y <= lm.hipY + 0.13f)))) {
                            // Never reject skin / punch black holes right on a 2-bin (~4 cm) shorts/skirt hem transition.
                            val atShortHem = isShortLegGarment && (frontLegCloth[(tBin - 1).coerceAtLeast(0)] == null || frontLegCloth[(tBin - 2).coerceAtLeast(0)] == null)
                            if (rLeg != null && !atShortHem) {
                                // FRONT legs keep skin-like texels (bare knees under shorts); only SIDE / outer-leg rows reject skin.
                                val rejectSkin = p.v.kind == ViewKind.SIDE || (abs(x) > 0.125f && (!isShortLegGarment || y > lm.hipY - 0.12f))
                                val isSkin = skinLike(c, skinChroma)
                                if ((rejectSkin && isSkin) || (!isSkin && !matchesCloth(rLeg))) continue
                            }
                        }
                    }
                    // On clothed torso rows: reject hanging arm-skin or beige wall slits below the armhole (and on all torso sides if sleeved).
                    if (torsoClothedRow || (isTorsoBody && sleeveless && chestClothRef != null && y in (lm.hipY + 0.04f)..(lm.shoulderY - 0.02f))) {
                        val belowArmpit = y < lm.shoulderY - if (sleeveless) 0.255f else 0.21f
                        val lateralRib = abs(nx) > 0.45f && abs(x) > 0.11f
                        if (torsoClothedRow && (belowArmpit || !sleeveless) && (p.v.kind == ViewKind.SIDE || (belowArmpit && abs(x) > 0.10f) || (!sleeveless && lateralRib)) && skinLike(c, skinChroma)) continue
                        if (p.v.kind == ViewKind.SIDE || (sleeveless && abs(x) > 0.105f)) {
                            val rMain = frontTorsoCloth[tBin] ?: (if (y >= lm.shoulderY - 0.28f) chestClothRef else null)
                            val rSide = frontSideCloth[tBin]
                            val hasRef = rMain != null || rSide != null
                            if (hasRef && !skinLike(c, skinChroma)) {
                                val ok = (rMain != null && matchesCloth(rMain)) || (rSide != null && matchesCloth(rSide))
                                if (!ok) continue
                            }
                        }
                    }
                    // Fingers/palms (beyond wrist bone): keep strictly skin-like so dark shorts/white cuffs/tank hems beside fingers do not stain hands.
                    if (parts != null && (cls!![o].toInt() == 4 || (handW > 0.55f && hw > 0.65f))) {
                        if (!skinLike(c, skinChroma)) continue
                    }
                    if (parts != null && (armW > 0.55f || (!sleeveless && uaW > 0.26f && y > lm.shoulderY - 0.06f)) && (cls == null || cls[o].toInt() != 4)) {
                        val armSideL = gw[BodyParts.UA_L] + gw[BodyParts.FA_L] > gw[BodyParts.UA_R] + gw[BodyParts.FA_R]
                        val faIdx = if (armSideL) BodyParts.FA_L else BodyParts.FA_R
                        val uaIdx = if (armSideL) BodyParts.UA_L else BodyParts.UA_R
                        val sEnd = frontSleeveEndY[uaIdx]
                        if (sleeveless && uaW > 0.25f && !skinLike(c, skinChroma)) continue
                        if (faW > 0.55f && frontArmBare[faIdx] && p.v.kind != ViewKind.FRONT && !skinLike(c, skinChroma)) continue
                        if (uaW > 0.20f && frontArmBare[uaIdx] && !sEnd.isNaN() && y < sEnd - 0.008f && !skinLike(c, skinChroma)) continue
                        // Clean sleeve texels at the deltoid (same colour as the shirt) are kept, not dropped as "wall/neck".
                        val cleanDeltoidSleeve = armW > 0.30f && !sleeveless && cls != null && cls[o].toInt().let { it == 2 || it == 8 } &&
                            y > lm.shoulderY - 0.05f && chestClothRef != null && !skinLike(c, skinChroma) && matchesClothFast(c, chestClothRef)
                        if (!cleanDeltoidSleeve && !p.armColourOk(c, gw, skinChroma, skin, y, sEnd, sleeveless)) continue
                    }
                    // Unify top-of-skull hair crown across FRONT/SIDE/BACK so overhead lighting/wall edges never create a stripe.
                    // Dark short hair: background wood shelves / ceilings behind the crown must never stain it tan.
                    if (hairLuma < 105f && isHeadCrown && isHairZone && ny > 0.66f &&
                        (lm.eyeY.isNaN() || y > lm.eyeY + 0.072f) && !skinLike(c, skinChroma)) {
                        val cLuma = (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3f
                        if (cLuma > hairLuma * 1.50f + 22f) c = mixArgb(c, hairCol, 0.92f)
                    }
                    if (isHeadCrown && isHairZone && ny > 0.35f && (d <= 5 || !skinLike(c, skinChroma))) {
                        val kCrown = (((ny - 0.35f) / 0.50f).coerceIn(0f, 1f)) * 0.35f
                        c = mixArgb(c, hairCol, kCrown)
                    }
                    // Very subtle top-of-crown blend only (a strong override painted tan arches / mud on the crown).
                    if (isHeadCrown && isHairZone && ny > 0.55f && d <= 4 && !skinLike(c, skinChroma)) {
                        c = mixArgb(c, hairCol, (((ny - 0.55f) / 0.45f).coerceIn(0f, 1f)) * 0.18f)
                    }
                    accR[o] += ((c shr 16) and 0xFF) * w; accG[o] += ((c shr 8) and 0xFF) * w; accB[o] += (c and 0xFF) * w; accW[o] += w
                    if (srcW != null) { val k = projectors.indexOf(p); if (k in 0..3) srcW[o * 4 + k] += w }
                }
            }
        }

        // Texels seen with enough total weight keep the photo colour; the rest are rebuilt from the confident texels
        // around them (smoothly), and low-confidence texels blend between the two so there are no stair-stepped seams.
        val conf = 0.2f
        val photo = IntArray(n)
        val out = IntArray(n)
        val have = BooleanArray(n)
        for (i in 0 until n) if (accW[i] > 0.01f) {
            photo[i] = pack(accR[i] / accW[i], accG[i] / accW[i], accB[i] / accW[i])
            if (accW[i] >= conf) { out[i] = photo[i]; have[i] = true }
        }
        // Pre-fill unseen bare upper-arm / elbow texels below the sleeve cuff using same-side height-slice skin so
        // UV hole-spreading never drags short-sleeve cloth downward onto the back or outer bicep.
        if (cls != null && xSide != null) {
            val lSkin = IntArray(240); val rSkin = IntArray(240)
            val lCnt = IntArray(240); val rCnt = IntArray(240)
            val lR = LongArray(240); val lG = LongArray(240); val lB = LongArray(240)
            val rR = LongArray(240); val rG = LongArray(240); val rB = LongArray(240)
            for (i in 0 until n) {
                if (!have[i] || (cls[i].toInt() != 2 && cls[i].toInt() != 3) || !skinLike(out[i], skinChroma)) continue
                val b = (yTex[i] / 10).coerceIn(0, 239)
                val pxCol = out[i]
                if (xSide[i].toInt() > 0) {
                    lR[b] += (pxCol shr 16) and 0xFF; lG[b] += (pxCol shr 8) and 0xFF; lB[b] += pxCol and 0xFF; lCnt[b]++
                } else if (xSide[i].toInt() < 0) {
                    rR[b] += (pxCol shr 16) and 0xFF; rG[b] += (pxCol shr 8) and 0xFF; rB[b] += pxCol and 0xFF; rCnt[b]++
                }
            }
            for (b in 0 until 240) {
                if (lCnt[b] > 0) lSkin[b] = pack(lR[b].toFloat() / lCnt[b], lG[b].toFloat() / lCnt[b], lB[b].toFloat() / lCnt[b])
                if (rCnt[b] > 0) rSkin[b] = pack(rR[b].toFloat() / rCnt[b], rG[b].toFloat() / rCnt[b], rB[b].toFloat() / rCnt[b])
            }
            val sEndL = frontSleeveEndY[BodyParts.UA_L]; val bareL = frontArmBare[BodyParts.UA_L]
            val sEndR = frontSleeveEndY[BodyParts.UA_R]; val bareR = frontArmBare[BodyParts.UA_R]
            for (i in 0 until n) {
                if (!covered[i] || have[i] || (cls[i].toInt() != 2 && cls[i].toInt() != 3)) continue
                val yM = yTex[i] / 1000f
                val isL = xSide[i].toInt() > 0
                val bare = if (isL) bareL else bareR
                val sEnd = if (isL) sEndL else sEndR
                if (!bare || sEnd.isNaN() || yM >= sEnd) continue
                val b = (yTex[i] / 10).coerceIn(0, 239)
                var col = if (isL) lSkin[b] else rSkin[b]
                if (col == 0) {
                    for (d in 1..6) {
                        val b1 = (b - d).coerceAtLeast(0); val b2 = (b + d).coerceAtMost(239)
                        col = if (isL) (if (lSkin[b1] != 0) lSkin[b1] else lSkin[b2]) else (if (rSkin[b1] != 0) rSkin[b1] else rSkin[b2])
                        if (col != 0) break
                    }
                }
                out[i] = if (col != 0) col else (skin or (0xFF shl 24))
                have[i] = true
            }
        }
        val legColor = meanColor(out, have, yTex, 0.12f, lm.hipY - 0.08f)
        val torsoColor = meanColor(out, have, yTex, lm.hipY + 0.06f, lm.shoulderY - 0.06f)
        val filled = BooleanArray(n) { covered[it] && !have[it] }
        val rowTopY = if (sleeveless) lm.shoulderY - 0.20f else lm.shoulderY - 0.02f
        val hasBack = projectors.any { it.v.kind == ViewKind.BACK }
        val nonSkinMaxMm = ((lm.shoulderY - if (sleeveless) 0.22f else 0.02f) * 1000f).toInt()
        fillHoles(out, have, covered, size, cls, { i -> yTex[i] / 1000f in (lm.hipY + 0.04f)..rowTopY }, yTex, xSide, hasBack, skinChroma, nonSkinMaxMm, frontTorsoIsCloth) { i ->
            val y = yTex[i] / 1000f
            val c = cls?.get(i)?.toInt() ?: -1
            when {
                c == 7 -> hairCol
                c == 8 && torsoColor != 0 -> torsoColor
                c == 4 || c == 0 || c == 2 || c == 3 -> skin or (0xFF shl 24)
                y < lm.hipY && legColor != 0 -> legColor            // inner thighs / crotch: trouser colour, never bare skin
                y < lm.shoulderY && torsoColor != 0 -> torsoColor
                else -> skin or (0xFF shl 24)
            }
        }
        smoothFilled(out, filled, covered, size)
        for (i in 0 until n) if (covered[i] && accW[i] > 0.01f && accW[i] < conf) {
            val t = accW[i] / conf; val k = t * t * (3f - 2f * t)
            out[i] = mixArgb(out[i], photo[i], k)
        }
        // Harmonize under-chin shadowed neck skin gently toward the clean face tone so head and neck join without a dark band.
        if (cls != null && !lm.eyeY.isNaN() && face != null) {
            val chinTop = (lm.eyeY - 0.055f) * 1000f
            val neckBot = (lm.shoulderY + 0.08f) * 1000f
            val tmpLab = DoubleArray(3)
            for (i in 0 until n) {
                if (!covered[i] || cls[i].toInt() != 0) continue
                val yy = yTex[i].toFloat()
                if (yy > chinTop || yy < neckBot) continue
                val c = out[i]
                if (!skinLike(c, skinChroma)) continue
                ColorMath.argbToLab(c, tmpLab)
                val lVal = tmpLab[0].toFloat()
                if (lVal < faceCheekL * 0.90f) {
                    val shadowAmt = ((faceCheekL * 0.90f - lVal) / max(20f, faceCheekL)).coerceIn(0f, 1f)
                    out[i] = mixArgb(c, skin or (0xFF shl 24), 0.38f * shadowAmt)
                }
            }
        }
        // Bare soles/toes from a standing photo are mostly background-bled guesses: paint them with the shoe colour.
        if (shoe != 0) for (i in 0 until n) {
            val f = (foot[i].toInt() and 0xFF) / 255f
            if (f > 0f) {
                val c = out[i]
                fun mix(sh: Int) = ((((c shr sh) and 0xFF) * (1f - f) + ((shoe shr sh) and 0xFF) * f) + 0.5f).toInt().coerceIn(0, 255)
                out[i] = (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
        }
        if (srcW != null) {
            val dbg = IntArray(n)
            val cols = intArrayOf(0xFF3030, 0x30FF30, 0x3060FF, 0x30FFFF)
            for (i in 0 until n) {
                if (!covered[i]) continue
                var best = -1; var bw = 0.02f
                for (k in 0..3) if (srcW[i * 4 + k] > bw) { bw = srcW[i * 4 + k]; best = k }
                dbg[i] = (0xFF shl 24) or (if (best < 0) 0x202020 else cols[best])
            }
            debugSource = dbg
        }
        return out
    }

    /**
     * Height anchors of one photo: avatar heights [0] and the photo rows [1] / body-axis columns [2] they map to,
     * strictly monotonic. Foot anchors are left out when the feet are cut off by the frame.
     */
    private fun anchorChain(v: PhotoView, lm: AvatarLandmarks, hipRow: Float = Float.NaN): Array<FloatArray> {
        fun avgRow(a: Int, b: Int) = (v.ly[a] + v.ly[b]) / 2f
        fun avgCol(a: Int, b: Int) = (v.lx[a] + v.lx[b]) / 2f
        val pxH = (v.maxY - v.minY + 1).toFloat()
        val ankleRow = avgRow(27, 28)
        val bottomCut = v.maxY >= v.h - 3 || ankleRow > v.maxY - 0.012f * pxH
        val topClipped = isTopHeadClipped(v)
        val cand = listOfNotNull(
            Triple(lm.soleY, v.maxY + 1f, avgCol(27, 28)).takeIf { !bottomCut },
            Triple(lm.ankleY, ankleRow, avgCol(27, 28)).takeIf { !bottomCut },
            Triple(lm.kneeY, avgRow(25, 26), avgCol(25, 26)).takeIf { avgRow(25, 26) < v.maxY - 0.02f * pxH },
            Triple(lm.hipY, if (hipRow.isNaN()) avgRow(23, 24) else hipRow, avgCol(23, 24)),
            Triple(lm.shoulderY, avgRow(11, 12), avgCol(11, 12)),
            Triple(lm.mouthY, avgRow(9, 10), avgCol(7, 8)),
            Triple(lm.eyeY, avgRow(2, 5), avgCol(7, 8)),
            Triple(lm.topY, v.minY.toFloat(), avgCol(7, 8)).takeIf { !topClipped },
        ).filter { !it.first.isNaN() }
        val keep = ArrayList<Triple<Float, Float, Float>>()
        for (c in cand) if (keep.isEmpty() || (c.first > keep.last().first + 0.02f && c.second < keep.last().second - 2f)) keep.add(c)
        return arrayOf(FloatArray(keep.size) { keep[it].first }, FloatArray(keep.size) { keep[it].second }, FloatArray(keep.size) { keep[it].third })
    }

    private fun chainSeg(ys: FloatArray, y: Float): Int {
        var k = 0
        while (k < ys.size - 2 && y > ys[k + 1]) k++
        return k
    }

    private fun chainRow(ch: Array<FloatArray>, y: Float): Float {
        val ys = ch[0]; val rows = ch[1]
        if (ys.size < 2) return rows.firstOrNull() ?: 0f
        val k = chainSeg(ys, y)
        return rows[k] + (rows[k + 1] - rows[k]) * (y - ys[k]) / (ys[k + 1] - ys[k])
    }

    private fun chainCol(ch: Array<FloatArray>, y: Float): Float {
        val ys = ch[0]; val cols = ch[2]
        if (ys.size < 2) return cols.firstOrNull() ?: 0f
        val k = chainSeg(ys, y)
        val t = ((y - ys[k]) / (ys[k + 1] - ys[k])).coerceIn(-0.5f, 1.5f)
        return cols[k] + (cols[k + 1] - cols[k]) * t
    }

    /**
     * Vertical registration of a back / side photo against the front photo. MediaPipe's hip landmarks from behind or
     * in profile are often several cm off, and a camera held higher or lower changes the body's proportions in the
     * photo. Clothing edges (shirt hem, waistband, shorts hem) run round the body at about one height, so the hip
     * anchor row is chosen to make this photo's colour profile down the body's middle match the front photo's, with a
     * pull towards the front's shoulder-hip-knee proportion (all there is when the clothes have no edges).
     */
    internal fun registerHip(front: PhotoView, v: PhotoView, lm: AvatarLandmarks): Float {
        fun avgRow(p: PhotoView, a: Int, b: Int) = (p.ly[a] + p.ly[b]) / 2f
        val fSh = avgRow(front, 11, 12); val fHip = avgRow(front, 23, 24); val fKn = avgRow(front, 25, 26)
        val sh = avgRow(v, 11, 12); val kn = avgRow(v, 25, 26)
        val span = kn - sh
        if (fKn - fSh < 10f || span < 10f) return Float.NaN
        val prior = sh + ((fHip - fSh) / (fKn - fSh)).coerceIn(0.45f, 0.75f) * span
        val fch = anchorChain(front, lm)
        fun armBands(p: PhotoView): List<FloatArray> {
            val r = 0.05f * (p.maxY - p.minY + 1)
            return listOf(intArrayOf(11, 13), intArrayOf(13, 15), intArrayOf(12, 14), intArrayOf(14, 16))
                .map { ab -> floatArrayOf(p.lx[ab[0]], p.ly[ab[0]], p.lx[ab[1]], p.ly[ab[1]], r) }
        }
        fun onArm(bands: List<FloatArray>, x: Float, y: Float): Boolean = bands.any { s ->
            val ex = s[2] - s[0]; val ey = s[3] - s[1]; val l2 = ex * ex + ey * ey
            val t = if (l2 < 1e-6f) 0f else (((x - s[0]) * ex + (y - s[1]) * ey) / l2).coerceIn(0f, 1f)
            val dx = x - (s[0] + t * ex); val dy = y - (s[1] + t * ey)
            dx * dx + dy * dy < s[4] * s[4]
        }
        // mean colour across the body's middle band at photo row [row] (centre column [c]); null if not enough body
        fun bandColour(p: PhotoView, bands: List<FloatArray>, row: Int, c: Float, half: Float): FloatArray? {
            if (row < 0 || row >= p.h) return null
            var r = 0f; var g = 0f; var b = 0f; var n = 0
            for (x in (c - half).toInt()..(c + half).toInt()) {
                if (x < 0 || x >= p.w) continue
                val i = row * p.w + x
                if (p.mask[i].toInt() == 0 || onArm(bands, x + 0.5f, row + 0.5f)) continue
                val px = p.px[i]; r += (px shr 16) and 0xFF; g += (px shr 8) and 0xFF; b += px and 0xFF; n++
            }
            return if (n < 3) null else floatArrayOf(r / n, g / n, b / n)
        }
        val fb = armBands(front); val vb = armBands(v)
        val fHalf = 0.12f * abs(front.lx[11] - front.lx[12])
        val vHalf = if (v.kind == ViewKind.SIDE) 0.04f * span else 0.12f * abs(v.lx[11] - v.lx[12])
        val y0 = lm.kneeY - 0.04f; val y1 = lm.shoulderY - 0.06f
        val n = ((y1 - y0) / 0.005f).toInt()
        if (n < 20) return prior
        val fCols = arrayOfNulls<FloatArray>(n)
        // Side torso columns too, so waistbands / crop-tops / tucked shirts register even when the centre strip is uniform.
        val fOff = 0.30f * abs(front.lx[11] - front.lx[12])
        val vOff = if (v.kind == ViewKind.SIDE) 0f else 0.30f * abs(v.lx[11] - v.lx[12])
        val fSide = arrayOfNulls<Array<FloatArray?>>(n)
        var contrast = 0f
        fun colourContrast(a: FloatArray?, b: FloatArray?) =
            if (a != null && b != null) abs(a[0] - b[0]) + abs(a[1] - b[1]) + abs(a[2] - b[2]) else 0f
        for (i in 0 until n) {
            val y = y0 + i * 0.005f
            val fr = chainRow(fch, y).toInt(); val fc = chainCol(fch, y)
            fCols[i] = bandColour(front, fb, fr, fc, fHalf)
            if (vOff > 0f) fSide[i] = arrayOf(bandColour(front, fb, fr, fc - fOff, fHalf), bandColour(front, fb, fr, fc + fOff, fHalf))
            // 1-step (5 mm) and 3-step (1.5 cm) deltas: a waistband / shadow spanning 1-2 cm has low single-step contrast.
            for (lag in intArrayOf(1, 3)) {
                if (i < lag) continue
                contrast = max(contrast, colourContrast(fCols[i], fCols[i - lag]))
                val s = fSide[i]; val sp = fSide[i - lag]
                if (s != null && sp != null) for (k in 0..1) contrast = max(contrast, colourContrast(s[k], sp[k]))
            }
        }
        if (contrast < 120f) return prior           // no clear clothing edge to lock onto
        var best = prior; var bestScore = Float.MAX_VALUE
        var cand = max(sh + 0.40f * span, prior - 0.07f * span)
        val candMax = min(sh + 0.80f * span, prior + 0.07f * span)
        while (cand <= candMax) {
            val ch = anchorChain(v, lm, cand)
            var sum = 0f; var cnt = 0
            for (i in 0 until n) {
                val y = y0 + i * 0.005f
                val vr = chainRow(ch, y).toInt(); val vc = chainCol(ch, y)
                val f = fCols[i]
                val b = if (f != null) bandColour(v, vb, vr, vc, vHalf) else null
                if (f != null && b != null) { sum += colourContrast(f, b); cnt++ }
                val fs = fSide[i]
                if (fs != null) for (k in 0..1) {
                    val fk = fs[k] ?: continue
                    val bk = bandColour(v, vb, vr, vc + (if (k == 0) -vOff else vOff), vHalf) ?: continue
                    sum += colourContrast(fk, bk); cnt++
                }
            }
            if (cnt > n / 3) {
                val score = sum / cnt + 40f * abs(cand - prior) / span
                if (score < bestScore) { bestScore = score; best = cand }
            }
            cand += 1f
        }
        if (debugPrint) println("BAKE registerHip ${v.kind} raw=${avgRow(v, 23, 24)} prior=$prior best=$best contrast=$contrast")
        return best
    }

    /** Allocation-free chromaticity + luminance garment check (eliminates FloatArray churn inside the 3M-texel bake loop). */
    private fun matchesClothFast(c: Int, ref: FloatArray): Boolean {
        val r = ((c shr 16) and 0xFF).toFloat(); val g = ((c shr 8) and 0xFF).toFloat(); val b = (c and 0xFF).toFloat()
        val s = max(r + g + b, 1f)
        val lum = s / 3f
        val dc = abs(r / s - ref[0]) + abs(g / s - ref[1]) + abs(b / s - ref[2])
        return if (ref[3] > 140f) {
            val refSpread = max(ref[0], max(ref[1], ref[2])) - min(ref[0], min(ref[1], ref[2]))
            val dcTol = if (refSpread < 0.045f) 0.052f else 0.065f
            dc <= dcTol && lum >= ref[3] * 0.34f
        } else {
            dc <= 0.072f && lum <= max(ref[3] * 2.0f, 138f)
        }
    }

    /** Allocation-free sameCloth variant for limb colour checks inside the inner projector loop. */
    private fun sameClothFast(c: Int, ref: FloatArray): Boolean {
        val r = ((c shr 16) and 0xFF).toFloat(); val g = ((c shr 8) and 0xFF).toFloat(); val b = (c and 0xFF).toFloat()
        val s = max(r + g + b, 1f)
        val lum = s / 3f
        val dc = abs(r / s - ref[0]) + abs(g / s - ref[1]) + abs(b / s - ref[2])
        val l = (lum + 8f) / (ref[3] + 8f)
        return dc < 0.1f && l in 0.45f..2.2f
    }

    /** (r, g, b) chromaticity and luminance of an ARGB colour. */
    private fun chroma(c: Int): FloatArray {
        val r = ((c shr 16) and 0xFF).toFloat(); val g = ((c shr 8) and 0xFF).toFloat(); val b = (c and 0xFF).toFloat()
        val s = max(r + g + b, 1f)
        return floatArrayOf(r / s, g / s, b / s, s / 3f)
    }

    /** Extended skin reference carrying RGB chroma [0..3] + CIE Lab [4..6] so white/beige clothing never spoofs skin. */
    private fun skinRef(skin: Int): FloatArray {
        val c = chroma(skin)
        val lab = ColorMath.argbToLab(skin)
        return floatArrayOf(c[0], c[1], c[2], c[3], lab[0].toFloat(), lab[1].toFloat(), lab[2].toFloat())
    }

    /** True when [c] has about the same chroma as [ref] and a brightness within a shading range of it. */
    internal fun sameCloth(c: Int, ref: FloatArray): Boolean {
        val k = chroma(c)
        val dc = abs(k[0] - ref[0]) + abs(k[1] - ref[1]) + abs(k[2] - ref[2])
        val l = (k[3] + 8f) / (ref[3] + 8f)
        return dc < 0.1f && l in 0.45f..2.2f
    }

    private fun medianColor(cs: List<Int>): Int {
        fun med(sh: Int) = cs.map { (it shr sh) and 0xFF }.sorted()[cs.size / 2]
        return (0xFF shl 24) or (med(16) shl 16) or (med(8) shl 8) or med(0)
    }

    private val srgbLin = DoubleArray(256) { i ->
        val c = i / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    private const val LAB_LUT_N = 4096
    private const val LAB_MAX_T = 1.08
    private val labFLut = DoubleArray(LAB_LUT_N + 1) { i ->
        val t = (i.toDouble() / LAB_LUT_N) * LAB_MAX_T
        val eps = 216.0 / 24389.0
        val kappa = 24389.0 / 27.0
        if (t > eps) cbrt(t) else (kappa * t + 16.0) / 116.0
    }
    private fun labF(t: Double): Double {
        val idx = ((t / LAB_MAX_T) * LAB_LUT_N).toInt().coerceIn(0, LAB_LUT_N)
        return labFLut[idx]
    }

    /** True when [c] is plausibly the same skin as [ref] (from [skinRef]/[chroma]): checks Lab warmth + saturation + hue. */
    internal fun skinLike(c: Int, ref: FloatArray): Boolean {
        if (ref.size >= 7) {
            val r = srgbLin[(c shr 16) and 0xFF]
            val g = srgbLin[(c shr 8) and 0xFF]
            val b = srgbLin[c and 0xFF]
            val fx = labF((0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047)
            val fy = labF(0.2126729 * r + 0.7151522 * g + 0.0721750 * b)
            val fz = labF((0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883)
            val l = 116.0 * fy - 16.0
            val a = 500.0 * (fx - fy)
            val lb = 200.0 * (fy - fz)
            val l0 = ref[4].toDouble(); val a0 = ref[5].toDouble(); val b0 = ref[6].toDouble()
            val sat = hypot(a, lb)
            val sat0 = hypot(a0, b0)
            // White/gray/black shirts have low chroma saturation (sat < 7) and low redness (a < 2.2); beige pants lack warmth a*.
            if (a < max(2.0, a0 * 0.34)) return false
            if (sat < max(7.2, sat0 * 0.40)) return false
            val dab = hypot(a - a0, lb - b0)
            if (dab > 15.5) return false
            return l in (l0 * 0.34)..min(93.5, l0 * 1.50)
        }
        return chromaIsSkin(chroma(c), ref)
    }

    private fun chromaIsSkin(k: FloatArray, ref: FloatArray): Boolean {
        val dc = abs(k[0] - ref[0]) + abs(k[1] - ref[1]) + abs(k[2] - ref[2])
        val l = k[3] / max(ref[3], 1f)
        if (ref.size >= 7) {
            val rgb = pack(k[0] * k[3] * 3f, k[1] * k[3] * 3f, k[2] * k[3] * 3f)
            return skinLike(rgb, ref)
        }
        return dc < 0.095f && l in 0.4f..1.9f
    }

    private fun softenDarkEar(c: Int, skin: Int, hairLab: DoubleArray, skinChroma: FloatArray): Int {
        val k = chroma(c)
        val lum = k[3]
        if (lum >= skinChroma[3] * 0.58f) return c
        // Never bleach hair covering the temple/ear area into beige skin.
        val r = srgbLin[(c shr 16) and 0xFF]; val g = srgbLin[(c shr 8) and 0xFF]; val b = srgbLin[c and 0xFF]
        val fx = labF((0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / 0.95047)
        val fy = labF(0.2126729 * r + 0.7151522 * g + 0.0721750 * b)
        val fz = labF((0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / 1.08883)
        val dl = 116.0 * fy - 16.0 - hairLab[0]
        val da = 500.0 * (fx - fy) - hairLab[1]
        val db = 200.0 * (fy - fz) - hairLab[2]
        if (dl * dl + da * da + db * db < 24.0 * 24.0) return c
        val t = ((skinChroma[3] * 0.58f - lum) / max(skinChroma[3] * 0.58f, 1f)).coerceIn(0f, 1f)
        return mixArgb(c, skin or (0xFF shl 24), 0.32f * t)
    }

    private fun distToSegmentRgb(c: Int, a: Int, b: Int): Float {
        val ar = ((a shr 16) and 0xFF).toFloat(); val ag = ((a shr 8) and 0xFF).toFloat(); val ab = (a and 0xFF).toFloat()
        val br = ((b shr 16) and 0xFF).toFloat(); val bg = ((b shr 8) and 0xFF).toFloat(); val bb = (b and 0xFF).toFloat()
        val cr = ((c shr 16) and 0xFF).toFloat(); val cg = ((c shr 8) and 0xFF).toFloat(); val cb = (c and 0xFF).toFloat()
        val dx = br - ar; val dy = bg - ag; val dz = bb - ab
        val l2 = dx * dx + dy * dy + dz * dz
        val t = if (l2 < 1e-4f) 0f else (((cr - ar) * dx + (cg - ag) * dy + (cb - ab) * dz) / l2).coerceIn(0f, 1f)
        val rx = cr - (ar + t * dx); val ry = cg - (ag + t * dy); val rz = cb - (ab + t * dz)
        return kotlin.math.sqrt(rx * rx + ry * ry + rz * rz)
    }

    /** Iteratively spreads colour into covered-but-unseen texels, wraps unseen garment rows at height y, then 6 texels into the gutters. */
    private fun fillHoles(
        out: IntArray, have: BooleanArray, covered: BooleanArray, size: Int, cls: ByteArray? = null,
        rowOk: ((Int) -> Boolean)? = null, yTex: ShortArray? = null, xSide: ByteArray? = null, hasBack: Boolean = true,
        skinChroma: FloatArray? = null, nonSkinMaxMm: Int = Int.MAX_VALUE, frontTorsoIsCloth: BooleanArray? = null,
        fallback: (Int) -> Int,
    ) {
        val n = size * size
        var covCount = 0
        for (i in 0 until n) if (covered[i]) covCount++
        val covIdx = IntArray(covCount)
        run { var k = 0; for (i in 0 until n) if (covered[i]) covIdx[k++] = i }
        var frontier = IntArray(covCount)
        var frontierN = 0
        var nextFrontier = IntArray(covCount)
        val inQueue = BooleanArray(n)
        fun initFrontier(onlyCovered: Boolean) {
            frontierN = 0
            inQueue.fill(false)
            if (onlyCovered) {
                for (ci in 0 until covCount) {
                    val o = covIdx[ci]
                    if (have[o]) continue
                    val x = o % size; val y = o / size
                    var touches = false
                    for (dy in -1..1) {
                        val yy = y + dy; if (yy < 0 || yy >= size) continue
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val xx = x + dx; if (xx < 0 || xx >= size) continue
                            val q = yy * size + xx
                            if (have[q] && (cls == null || cls[q] == cls[o])) { touches = true; break }
                        }
                        if (touches) break
                    }
                    if (touches) { frontier[frontierN++] = o; inQueue[o] = true }
                }
            } else {
                for (o in 0 until n) {
                    if (have[o]) continue
                    val x = o % size; val y = o / size
                    var touches = false
                    for (dy in -1..1) {
                        val yy = y + dy; if (yy < 0 || yy >= size) continue
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val xx = x + dx; if (xx < 0 || xx >= size) continue
                            if (have[yy * size + xx]) { touches = true; break }
                        }
                        if (touches) break
                    }
                    if (touches) { frontier[frontierN++] = o; inQueue[o] = true }
                }
            }
        }
        val addIdx = IntArray(covCount)
        val addCol = IntArray(covCount)
        fun runSpread(passes: Int, onlyCovered: Boolean) {
            if (passes <= 0) return
            initFrontier(onlyCovered)
            repeat(passes) {
                if (frontierN == 0) return@repeat
                var addN = 0
                var nextN = 0
                for (fi in 0 until frontierN) {
                    val o = frontier[fi]
                    if (have[o] || (onlyCovered && !covered[o])) continue
                    val x = o % size; val y = o / size
                    var r = 0; var g = 0; var b = 0; var c = 0
                    for (dy in -1..1) {
                        val yy = y + dy; if (yy < 0 || yy >= size) continue
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val xx = x + dx; if (xx < 0 || xx >= size) continue
                            val q = yy * size + xx
                            if (have[q] && (!onlyCovered || cls == null || cls[q] == cls[o])) {
                                r += (out[q] shr 16) and 0xFF; g += (out[q] shr 8) and 0xFF; b += out[q] and 0xFF; c++
                            }
                        }
                    }
                    if (c > 0) {
                        addIdx[addN] = o; addCol[addN] = pack(r.toFloat() / c, g.toFloat() / c, b.toFloat() / c); addN++
                    }
                }
                for (k in 0 until addN) {
                    val o = addIdx[k]
                    out[o] = addCol[k]; have[o] = true
                    val x = o % size; val y = o / size
                    for (dy in -1..1) {
                        val yy = y + dy; if (yy < 0 || yy >= size) continue
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val xx = x + dx; if (xx < 0 || xx >= size) continue
                            val q = yy * size + xx
                            if (!have[q] && !inQueue[q] && (!onlyCovered || covered[q])) {
                                inQueue[q] = true
                                if (nextN == nextFrontier.size) nextFrontier = nextFrontier.copyOf(nextFrontier.size * 2)
                                nextFrontier[nextN++] = q
                            }
                        }
                    }
                }
                val tmp = frontier; frontier = nextFrontier; nextFrontier = tmp
                frontierN = nextN
            }
        }
        // Narrow front/back torso crevices only; fill wide torso/leg garment gaps by 1 cm height slice BEFORE wide spread so stray sleeve/hair borders never dilate.
        if (cls != null && rowOk != null) rowFill(out, have, covered, cls, size, rowOk, 24)
        runSpread(if (cls != null) 2 else 60, true)
        if (cls != null && yTex != null && xSide != null) heightBandFill(out, have, covered, covIdx, cls, yTex, xSide, skinChroma, nonSkinMaxMm, frontTorsoIsCloth)
        if (cls != null) runSpread(if (hasBack) 14 else 2, true)
        // Remaining unseen areas (head/neck, hands, or empty bins): smooth pull-push fill within each semantic body class.
        if (cls != null) for (c in 0..8) {
            val inClass = BooleanArray(n) { covered[it] && cls[it].toInt() == c }
            val haveC = BooleanArray(n) { have[it] && inClass[it] }
            pullPushFill(out, haveC, inClass, size)
            for (ci in 0 until covCount) {
                val i = covIdx[ci]
                if (haveC[i]) have[i] = true
            }
        }
        for (ci in 0 until covCount) {
            val i = covIdx[ci]
            if (!have[i]) { out[i] = fallback(i); have[i] = true }
        }
        runSpread(6, false)
        for (i in 0 until n) if (!have[i]) out[i] = fallback(i)
    }

    /** Fills unseen garment texels (torso/arms/legs) from the median colour of known same-class texels at the same 1 cm height slice. */
    private fun heightBandFill(
        out: IntArray, have: BooleanArray, covered: BooleanArray, covIdx: IntArray, cls: ByteArray, yTex: ShortArray, xSide: ByteArray,
        skinChroma: FloatArray? = null, nonSkinMaxMm: Int = Int.MAX_VALUE, frontTorsoIsCloth: BooleanArray? = null,
    ) {
        val bins = 240
        val hist = IntArray(bins * 3 * 64)
        val cnt = IntArray(bins)
        val fillCol = IntArray(bins)
        val fillOk = BooleanArray(bins)
        fun fillGroup(c: Int, targetSide: Int, allowOppositeSide: Boolean, preferNonSkin: Boolean = false) {
            hist.fill(0); cnt.fill(0); fillOk.fill(false)
            for (ci in covIdx.indices) {
                val i = covIdx[ci]
                if (!have[i] || cls[i].toInt() != c) continue
                if (targetSide != 0 && xSide[i].toInt() != targetSide && !allowOppositeSide) continue
                val px = out[i]
                if (preferNonSkin && skinChroma != null && skinLike(px, skinChroma)) continue
                val b = (yTex[i] / 10).coerceIn(0, bins - 1)
                val base = b * 192
                hist[base + (((px shr 16) and 0xFF) ushr 2)]++
                hist[base + 64 + (((px shr 8) and 0xFF) ushr 2)]++
                hist[base + 128 + ((px and 0xFF) ushr 2)]++
                cnt[b]++
            }
            for (b in 0 until bins) {
                var rad = 0; var tot = cnt[b]
                // Keep the garment boundary strict (torso vs trousers): don't borrow colour from far-away height slices.
                while (tot < 6 && rad < 4) {
                    rad++
                    if (b - rad >= 0) tot += cnt[b - rad]
                    if (b + rad < bins) tot += cnt[b + rad]
                }
                if (tot == 0) continue
                val bLo = max(0, b - rad); val bHi = min(bins - 1, b + rad)
                val target = tot / 2
                fun medChannel(chOff: Int): Int {
                    var acc = 0
                    for (v in 0 until 64) {
                        for (k in bLo..bHi) acc += hist[k * 192 + chOff + v]
                        if (acc > target) return (v shl 2) + 2
                    }
                    return 128
                }
                fillCol[b] = (0xFF shl 24) or (medChannel(0) shl 16) or (medChannel(64) shl 8) or medChannel(128)
                fillOk[b] = true
            }
            // Edge-preserving vertical bilateral smooth across same-garment height slices so unseen backs never form horizontal shadow stripes.
            val smoothCol = IntArray(bins)
            for (b in 0 until bins) {
                if (!fillOk[b]) continue
                val base = fillCol[b]
                val br = ((base shr 16) and 0xFF).toFloat(); val bg = ((base shr 8) and 0xFF).toFloat(); val bb = (base and 0xFF).toFloat()
                val bs = max(br + bg + bb, 1f); val brC = br / bs; val bgC = bg / bs; val bbC = bb / bs; val blum = bs / 3f
                var sr = 0f; var sg = 0f; var sb = 0f; var sw = 0f
                for (k in max(0, b - 5)..min(bins - 1, b + 5)) {
                    if (!fillOk[k]) continue
                    val col = fillCol[k]
                    val cr = ((col shr 16) and 0xFF).toFloat(); val cg = ((col shr 8) and 0xFF).toFloat(); val cb = (col and 0xFF).toFloat()
                    val cs = max(cr + cg + cb, 1f); val clum = cs / 3f
                    val dc = abs(cr / cs - brC) + abs(cg / cs - bgC) + abs(cb / cs - bbC)
                    if (dc < 0.06f && abs(clum - blum) < 110f) {
                        val wt = 1f - abs(k - b) / 6f
                        sr += cr * wt; sg += cg * wt; sb += cb * wt; sw += wt
                    }
                }
                smoothCol[b] = if (sw > 0f) pack(sr / sw, sg / sw, sb / sw) else base
            }
            for (ci in covIdx.indices) {
                val i = covIdx[ci]
                if (have[i] || cls[i].toInt() != c) continue
                if (targetSide != 0 && xSide[i].toInt() != targetSide) continue
                if (preferNonSkin) {
                    if (yTex[i].toInt() > nonSkinMaxMm) continue
                    if (frontTorsoIsCloth != null) {
                        val tb = (yTex[i] / 50).coerceIn(0, frontTorsoIsCloth.size - 1)
                        if (!frontTorsoIsCloth[tb]) continue
                    }
                }
                val b = (yTex[i] / 10).coerceIn(0, bins - 1)
                if (fillOk[b]) { out[i] = smoothCol[b]; have[i] = true }
            }
        }
        if (skinChroma != null) fillGroup(1, 0, true, preferNonSkin = true)
        fillGroup(1, 0, true)
        for (c in intArrayOf(5, 6)) {
            fillGroup(c, -1, false); fillGroup(c, 1, false)
            // Fallback to opposite side at the same height if one leg side has sparse coverage.
            fillGroup(c, -1, true); fillGroup(c, 1, true)
        }
    }

    /** Linear interpolation along each atlas row across torso holes (where [rowOk]) bounded by known torso texels. */
    private fun rowFill(out: IntArray, have: BooleanArray, covered: BooleanArray, cls: ByteArray, size: Int, rowOk: (Int) -> Boolean, maxGap: Int = 160) {
        val add = ArrayList<Int>(); val addC = ArrayList<Int>()
        for (y in 0 until size) {
            var x = 0
            while (x < size) {
                val o = y * size + x
                if (!covered[o] || have[o] || cls[o].toInt() != 1 || !rowOk(o)) { x++; continue }
                val c = cls[o]
                var e = x
                while (e < size && covered[y * size + e] && !have[y * size + e] && cls[y * size + e] == c && rowOk(y * size + e)) e++
                val l = x - 1; val r = e
                if (l >= 0 && r < size && e - x <= maxGap) {
                    val lo = y * size + l; val ro = y * size + r
                    if (have[lo] && have[ro] && cls[lo] == c && cls[ro] == c) {
                        val a = out[lo]; val b = out[ro]
                        for (k in x until e) { add.add(y * size + k); addC.add(mixArgb(a, b, (k - l).toFloat() / (r - l))) }
                    }
                }
                x = e
            }
        }
        for (k in add.indices) { out[add[k]] = addC[k]; have[add[k]] = true }
    }

    /**
     * Fills every covered texel that has no colour yet from a half-resolution pull-push pyramid of the texels that have
     * one (each hole takes a smooth blend of the nearest known colours, however large it is).
     */
    private fun pullPushFill(out: IntArray, have: BooleanArray, covered: BooleanArray, size: Int) {
        val levels = ArrayList<FloatArray>(); val dims = ArrayList<Int>()
        var w = (size + 1) / 2
        val l1 = FloatArray(w * w * 4)
        for (y in 0 until w) for (x in 0 until w) {
            var r = 0f; var g = 0f; var b = 0f; var c = 0
            for (dy in 0..1) for (dx in 0..1) {
                val sx = 2 * x + dx; val sy = 2 * y + dy
                if (sx >= size || sy >= size) continue
                val o = sy * size + sx
                if (!have[o]) continue
                r += (out[o] shr 16) and 0xFF; g += (out[o] shr 8) and 0xFF; b += out[o] and 0xFF; c++
            }
            val k = (y * w + x) * 4
            if (c > 0) { l1[k] = r / c; l1[k + 1] = g / c; l1[k + 2] = b / c; l1[k + 3] = c / 4f }
        }
        if (!have.any { it }) return
        levels.add(l1); dims.add(w)
        while (w > 1) {
            val src = levels.last(); val nw = (w + 1) / 2
            val dst = FloatArray(nw * nw * 4)
            for (y in 0 until nw) for (x in 0 until nw) {
                var r = 0f; var g = 0f; var b = 0f; var sw = 0f
                for (dy in 0..1) for (dx in 0..1) {
                    val sx = 2 * x + dx; val sy = 2 * y + dy
                    if (sx >= w || sy >= w) continue
                    val k = (sy * w + sx) * 4
                    val ww = src[k + 3]; if (ww <= 0f) continue
                    r += src[k] * ww; g += src[k + 1] * ww; b += src[k + 2] * ww; sw += ww
                }
                val k = (y * nw + x) * 4
                if (sw > 0f) { dst[k] = r / sw; dst[k + 1] = g / sw; dst[k + 2] = b / sw; dst[k + 3] = min(1f, sw) }
            }
            levels.add(dst); dims.add(nw); w = nw
        }
        for (li in levels.size - 2 downTo 0) {
            val fine = levels[li]; val coarse = levels[li + 1]; val fw = dims[li]; val cw = dims[li + 1]
            for (y in 0 until fw) for (x in 0 until fw) {
                val k = (y * fw + x) * 4
                val ww = fine[k + 3]
                if (ww >= 1f) continue
                val ck = (min(y / 2, cw - 1) * cw + min(x / 2, cw - 1)) * 4
                for (ch in 0..2) fine[k + ch] = fine[k + ch] * ww + coarse[ck + ch] * (1f - ww)
                fine[k + 3] = 1f
            }
        }
        val half = dims[0]
        for (y in 0 until size) for (x in 0 until size) {
            val o = y * size + x
            if (!covered[o] || have[o]) continue
            // bilinear from the half-resolution level
            val fx = ((x - 0.5f) / 2f).coerceIn(0f, half - 1f); val fy = ((y - 0.5f) / 2f).coerceIn(0f, half - 1f)
            val x0 = fx.toInt(); val y0 = fy.toInt(); val x1 = min(x0 + 1, half - 1); val y1 = min(y0 + 1, half - 1)
            val tx = fx - x0; val ty = fy - y0
            fun ch(c: Int): Float {
                val a = l1[(y0 * half + x0) * 4 + c]; val b = l1[(y0 * half + x1) * 4 + c]
                val cc = l1[(y1 * half + x0) * 4 + c]; val d = l1[(y1 * half + x1) * 4 + c]
                return (a + (b - a) * tx) * (1f - ty) + (cc + (d - cc) * tx) * ty
            }
            out[o] = pack(ch(0), ch(1), ch(2)); have[o] = true
        }
    }

    /** Blurs the rebuilt (filled) texels over their 5x5 covered neighbourhood so the fill has no square-grown blocks. */
    private fun smoothFilled(out: IntArray, filled: BooleanArray, covered: BooleanArray, size: Int) {
        var cntF = 0
        for (o in filled.indices) if (filled[o]) cntF++
        if (cntF == 0) return
        val idx = IntArray(cntF)
        run { var k = 0; for (o in filled.indices) if (filled[o]) idx[k++] = o }
        repeat(2) {
            val src = out.copyOf()
            for (k in 0 until cntF) {
                val o = idx[k]
                val x = o % size; val y = o / size
                var r = 0; var g = 0; var b = 0; var c = 0
                for (dy in -2..2) {
                    val yy = y + dy; if (yy < 0 || yy >= size) continue
                    for (dx in -2..2) {
                        val xx = x + dx; if (xx < 0 || xx >= size) continue
                        val q = yy * size + xx
                        if (!covered[q]) continue
                        r += (src[q] shr 16) and 0xFF; g += (src[q] shr 8) and 0xFF; b += src[q] and 0xFF; c++
                    }
                }
                if (c > 0) out[o] = pack(r.toFloat() / c, g.toFloat() / c, b.toFloat() / c)
            }
        }
    }

    /** Mean colour of confident texels with height in [y0, y1] (m); 0 when there are too few. */
    internal fun meanColor(col: IntArray, have: BooleanArray, yTex: ShortArray, y0: Float, y1: Float): Int {
        var r = 0L; var g = 0L; var b = 0L; var c = 0L
        val lo = (y0 * 1000f).toInt(); val hi = (y1 * 1000f).toInt()
        for (i in col.indices) if (have[i] && yTex[i] in lo..hi) { r += (col[i] shr 16) and 0xFF; g += (col[i] shr 8) and 0xFF; b += col[i] and 0xFF; c++ }
        return if (c < 200) 0 else pack(r.toFloat() / c, g.toFloat() / c, b.toFloat() / c)
    }

    internal fun mixArgb(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((((a shr s) and 0xFF) * (1f - t) + ((b shr s) and 0xFF) * t) + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Unsharp mask (5x5 box blur, amount 0.6): restores some of the crispness lost to the small live frames. */
    internal fun sharpen(src: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(src.size) { 0xFF shl 24 }
        val tmp = FloatArray(src.size)
        val col = FloatArray(h)
        for (ch in 0..2) {
            val sh = 16 - 8 * ch
            // horizontal 5-tap box blur
            for (y in 0 until h) {
                var acc = 0f
                for (x in -2..2) acc += ((src[y * w + x.coerceIn(0, w - 1)] shr sh) and 0xFF)
                for (x in 0 until w) {
                    tmp[y * w + x] = acc / 5f
                    acc += ((src[y * w + (x + 3).coerceIn(0, w - 1)] shr sh) and 0xFF) - ((src[y * w + (x - 2).coerceIn(0, w - 1)] shr sh) and 0xFF)
                }
            }
            // vertical blur of that, then unsharp
            for (x in 0 until w) {
                for (y in 0 until h) col[y] = tmp[y * w + x]
                var acc = 0f
                for (y in -2..2) acc += col[y.coerceIn(0, h - 1)]
                for (y in 0 until h) {
                    val blur = acc / 5f
                    val c = (src[y * w + x] shr sh) and 0xFF
                    val v = (c + 0.25f * (c - blur)).toInt().coerceIn(0, 255)
                    out[y * w + x] = out[y * w + x] or (v shl sh)
                    acc += col[(y + 3).coerceIn(0, h - 1)] - col[(y - 2).coerceIn(0, h - 1)]
                }
            }
        }
        return out
    }

    /** Per render-vertex weight of the hand bones (wrist / metacarpal / fingers) from the skin weights. */
    fun handWeights(rig: Rig, nVerts: Int): FloatArray {
        val isHand = BooleanArray(rig.size) { rig.names[it].let { n -> n.startsWith("wrist") || n.startsWith("finger") || n.startsWith("metacarpal") } }
        return FloatArray(nVerts) { v ->
            var s = 0f
            for (k in 0 until 4) if (isHand[rig.skinIdx[v * 4 + k].toInt() and 0xFF]) s += rig.skinW[v * 4 + k]
            s
        }
    }

    private fun bilinearTile(f: FaceProjection, x: Float, y: Float): Int {
        val x0 = x.toInt(); val y0 = y.toInt(); val fx = x - x0; val fy = y - y0
        fun px(xx: Int, yy: Int) = f.argb[(f.tileY + yy) * f.atlasW + f.tileX + xx]
        fun ch(s: Int): Int {
            val a = (px(x0, y0) shr s) and 0xFF; val b = (px(x0 + 1, y0) shr s) and 0xFF
            val c = (px(x0, y0 + 1) shr s) and 0xFF; val d = (px(x0 + 1, y0 + 1) shr s) and 0xFF
            val top = a + (b - a) * fx; val bot = c + (d - c) * fx
            return (top + (bot - top) * fy + 0.5f).toInt()
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun pack(r: Float, g: Float, b: Float) =
        (0xFF shl 24) or (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)

    private fun bilinear(px: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val xf = x.coerceIn(0f, w - 1f); val yf = y.coerceIn(0f, h - 1f)
        val x0 = xf.toInt(); val y0 = yf.toInt(); val x1 = min(x0 + 1, w - 1); val y1 = min(y0 + 1, h - 1)
        val fx = xf - x0; val fy = yf - y0
        fun ch(s: Int): Int {
            val a = (px[y0 * w + x0] shr s) and 0xFF; val b = (px[y0 * w + x1] shr s) and 0xFF
            val c = (px[y1 * w + x0] shr s) and 0xFF; val d = (px[y1 * w + x1] shr s) and 0xFF
            val top = a + (b - a) * fx; val bot = c + (d - c) * fx
            return (top + (bot - top) * fy + 0.5f).toInt()
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Chamfer distance (px) from each person pixel to the nearest background pixel; 0 outside the person. */
    internal fun insideDistance(mask: ByteArray, w: Int, h: Int): IntArray {
        val inf = 1 shl 20
        val d = IntArray(w * h) { if (mask[it].toInt() != 0) inf else 0 }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (d[i] == 0) continue
            var m = d[i]
            if (x == 0 || y == 0) m = 1 else { m = min(m, d[i - 1] + 1); m = min(m, d[i - w] + 1); m = min(m, d[i - w - 1] + 2); if (x < w - 1) m = min(m, d[i - w + 1] + 2) }
            d[i] = m
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            if (d[i] == 0) continue
            var m = d[i]
            if (x == w - 1 || y == h - 1) m = min(m, 1) else { m = min(m, d[i + 1] + 1); m = min(m, d[i + w] + 1); m = min(m, d[i + w + 1] + 2); if (x > 0) m = min(m, d[i + w - 1] + 2) }
            d[i] = m
        }
        return d
    }

    /** Mid (x, z) of the head above eye level, used to anchor the anatomical hairline curve. */
    private fun estimateHeadCenter(pos: FloatArray, nVerts: Int, lm: AvatarLandmarks): FloatArray {
        if (lm.eyeY.isNaN()) return floatArrayOf(0f, 0f)
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (i in 0 until nVerts) {
            val y = pos[i * 3 + 1]
            if (y < lm.eyeY - 0.01f) continue
            val x = pos[i * 3]; val z = pos[i * 3 + 2]
            if (abs(x) > 0.14f) continue
            minX = min(minX, x); maxX = max(maxX, x)
            minZ = min(minZ, z); maxZ = max(maxZ, z)
        }
        return if (maxX < minX) floatArrayOf(0f, 0f) else floatArrayOf((minX + maxX) * 0.5f, (minZ + maxZ) * 0.5f)
    }

    /** True for upper/back scalp texels above the anatomical hairline so unseen hair never fills with skin. */
    private fun isScalpHairZone(
        x: Float, y: Float, z: Float, cx: Float, cz: Float, eyeY: Float, frontHairlineDy: Float = 0.056f,
    ): Boolean {
        val dx = x - cx; val dz = z - cz
        val r = kotlin.math.sqrt(dx * dx + dz * dz)
        if (r > 0.135f) return false
        val dy = y - eyeY
        if (dy < -0.055f) return false
        val cosPhi = if (r < 1e-4f) 0f else dz / r
        val wf = max(0f, cosPhi).let { it * it }
        val wb = max(0f, -cosPhi).let { it * it }
        val ws = max(0f, 1f - wf - wb)
        val thr = (wf * frontHairlineDy + wb * -0.044f + ws * 0.022f) / (wf + wb + ws).coerceAtLeast(1e-3f)
        return dy >= thr
    }

    /** Samples real crown/hair colour from interior top-of-head pixels across available photos (falls back to darker skin). */
    private fun sampleHairColor(views: PhotoViews, skinChroma: FloatArray, lm: AvatarLandmarks): Int {
        val samples = ArrayList<Int>()
        for (v in views.all) {
            val d = insideDistance(v.mask, v.w, v.h)
            val eyeRow = (v.ly[2] + v.ly[5]) * 0.5f
            val top = v.minY.toFloat()
            val span = eyeRow - top
            if (span < 10f) continue
            val earCx = (v.lx[7] + v.lx[8]) * 0.5f
            val r0 = max(0, (top + span * 0.14f).toInt())
            val r1 = min(v.h - 1, (top + span * 0.42f).toInt())
            val hw = max(6f, span * 0.50f).toInt()
            for (y in r0..r1 step 2) for (x in max(0, earCx.toInt() - hw)..min(v.w - 1, earCx.toInt() + hw) step 2) {
                if (d[y * v.w + x] >= 5) {
                    val px = v.px[y * v.w + x]
                    if (!skinLike(px, skinChroma)) samples.add(px)
                }
            }
        }
        if (samples.size >= 12) return medianColor(samples)
        val r = (skinChroma[3] * 0.35f).toInt().coerceIn(25, 90)
        return if (samples.isEmpty()) pack(r.toFloat(), r * 0.9f, r * 0.85f) else medianColor(samples)
    }

    /** Estimates front forehead hairline height above eyeY (m) so the hair shell never protrudes over bare forehead skin. */
    fun estimateFrontHairlineDy(front: PhotoView, lm: AvatarLandmarks, skin: Int): Float {
        if (lm.eyeY.isNaN()) return 0.056f
        val skinC = skinRef(skin)
        val eyeRow = (front.ly[2] + front.ly[5]) * 0.5f
        val pxPerM = (front.maxY + 1f - eyeRow) / lm.eyeY
        if (pxPerM < 50f) return 0.056f
        val cx = ((front.lx[2] + front.lx[5]) * 0.5f).toInt().coerceIn(2, front.w - 3)
        val maxRows = (0.095f * pxPerM).toInt()
        val minRows = (0.038f * pxPerM).toInt()
        var nonSkinRun = 0
        for (dyPx in minRows..maxRows) {
            val row = (eyeRow - dyPx).toInt()
            if (row < 0) break
            var skinVotes = 0; var tot = 0
            for (dx in -4..4 step 2) {
                val x = (cx + dx).coerceIn(0, front.w - 1)
                if (front.mask[row * front.w + x].toInt() == 0) continue
                tot++
                if (skinLike(front.px[row * front.w + x], skinC)) skinVotes++
            }
            if (tot >= 2 && skinVotes * 2 < tot) {
                if (++nonSkinRun >= 3) {
                    // Short light-wall buzz cuts read as "skin" up the scalp; never let the hairline climb into the crown.
                    return ((dyPx - 2) / pxPerM).coerceIn(0.040f, 0.064f)
                }
            } else {
                nonSkinRun = 0
            }
        }
        return 0.056f
    }

    /** Estimates how far hair hangs below the chin in the BACK photo (m, 0 for short hair). */
    fun estimateBackHairDrop(views: PhotoViews, lm: AvatarLandmarks, skin: Int): Float {
        val back = views.back ?: return 0f
        if (lm.eyeY.isNaN()) return 0f
        val skinC = skinRef(skin)
        val hairCol = sampleHairColor(views, skinC, lm)
        val hairLab = ColorMath.argbToLab(hairCol)
        val eyeRow = (back.ly[2] + back.ly[5]) * 0.5f
        val pxPerM = (back.maxY + 1f - eyeRow) / lm.eyeY
        if (pxPerM < 50f) return 0f
        val cx = ((back.lx[11] + back.lx[12]) * 0.5f).toInt().coerceIn(4, back.w - 5)
        val startDy = 0.07f
        var lastHairDy = 0f
        for (k in 1..18) {
            val dy = startDy + k * 0.01f
            val row = (eyeRow + dy * pxPerM).toInt()
            if (row >= back.h) break
            var match = 0; var tot = 0
            for (dx in -12..12 step 3) {
                val x = (cx + dx).coerceIn(0, back.w - 1)
                if (back.mask[row * back.w + x].toInt() == 0) continue
                tot++
                val px = back.px[row * back.w + x]
                if (!skinLike(px, skinC) && ColorMath.deltaE(ColorMath.argbToLab(px), hairLab) < 22.0) match++
            }
            if (tot >= 3 && match * 2 >= tot) lastHairDy = dy - startDy else if (lastHairDy > 0.02f) break
        }
        return lastHairDy.coerceIn(0f, 0.16f)
    }

    private fun sampleFaceCheekL(face: FaceProjection): Float {
        val tw = face.tileW; val th = face.tileH
        var sum = 0.0; var cnt = 0
        val tmp = DoubleArray(3)
        for (y in (th * 0.32f).toInt() until (th * 0.62f).toInt() step 4) {
            for (x in (tw * 0.34f).toInt() until (tw * 0.66f).toInt() step 4) {
                ColorMath.argbToLab(face.argb[(face.tileY + y) * face.atlasW + face.tileX + x], tmp)
                sum += tmp[0]; cnt++
            }
        }
        return if (cnt > 0) (sum / cnt).toFloat() else 60f
    }

    /** Per-channel luminance match between high-res close-up FaceProjection and the body's front face/neck skin. */
    private fun computeFaceGain(face: FaceProjection, front: PhotoView, fallbackSkin: Int): FloatArray? {
        val tw = face.tileW; val th = face.tileH
        var fr = 0L; var fg = 0L; var fb = 0L; var fc = 0
        for (y in (th * 0.28f).toInt() until (th * 0.62f).toInt() step 2) {
            for (x in (tw * 0.34f).toInt() until (tw * 0.66f).toInt() step 2) {
                val c = face.argb[(face.tileY + y) * face.atlasW + face.tileX + x]
                fr += (c shr 16) and 0xFF; fg += (c shr 8) and 0xFF; fb += c and 0xFF; fc++
            }
        }
        if (fc < 40) return null
        val fAvgR = fr.toFloat() / fc; val fAvgG = fg.toFloat() / fc; val fAvgB = fb.toFloat() / fc
        // Sample cheek/forehead region of front photo directly to align studio exposure against body photo.
        val cx0 = ((front.lx[2] + front.lx[5]) * 0.5f).toInt()
        val cy0 = ((front.ly[2] + front.ly[5]) * 0.5f + 0.01f * (front.maxY - front.minY)).toInt()
        val rad = max(3, (0.015f * (front.maxY - front.minY)).toInt())
        var br = 0L; var bg = 0L; var bb = 0L; var bc = 0
        for (y in max(0, cy0 - rad)..min(front.h - 1, cy0 + rad * 2)) {
            for (x in max(0, cx0 - rad)..min(front.w - 1, cx0 + rad)) {
                if (front.mask[y * front.w + x].toInt() == 0) continue
                val c = front.px[y * front.w + x]
                br += (c shr 16) and 0xFF; bg += (c shr 8) and 0xFF; bb += c and 0xFF; bc++
            }
        }
        val bAvgR = if (bc >= 10) br.toFloat() / bc else ((fallbackSkin shr 16) and 0xFF).toFloat()
        val bAvgG = if (bc >= 10) bg.toFloat() / bc else ((fallbackSkin shr 8) and 0xFF).toFloat()
        val bAvgB = if (bc >= 10) bb.toFloat() / bc else (fallbackSkin and 0xFF).toFloat()
        val lFace = max(20f, 0.299f * fAvgR + 0.587f * fAvgG + 0.114f * fAvgB)
        val lBody = max(20f, 0.299f * bAvgR + 0.587f * bAvgG + 0.114f * bAvgB)
        val gAll = (lBody / lFace).coerceIn(0.90f, 1.12f)
        fun chGain(bAvg: Float, fAvg: Float): Float {
            val raw = (bAvg / max(20f, fAvg)).coerceIn(0.86f, 1.16f)
            return 1f + ((gAll * 0.55f + raw * 0.45f) - 1f) * 0.48f
        }
        return floatArrayOf(chGain(bAvgR, fAvgR), chGain(bAvgG, fAvgG), chGain(bAvgB, fAvgB))
    }

    private fun applyGain(c: Int, gain: FloatArray): Int {
        val r = (((c shr 16) and 0xFF) * gain[0]).toInt().coerceIn(0, 255)
        val g = (((c shr 8) and 0xFF) * gain[1]).toInt().coerceIn(0, 255)
        val b = ((c and 0xFF) * gain[2]).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** True when the photo's head top sits against a flat cropped border instead of a natural rounded crown. */
    private fun isTopHeadClipped(v: PhotoView): Boolean {
        if (v.minY <= 4) return true
        // Wide bouffant / flat hairdos sitting cleanly inside the frame are never clipped; only inspect near the top image edge.
        if (v.minY > 14) return false
        val row = min(v.h - 1, v.minY + 3)
        val earSpan = abs(v.lx[7] - v.lx[8]).coerceAtLeast(12f)
        val cx = ((v.lx[7] + v.lx[8]) * 0.5f).toInt()
        val maxSpan = max(earSpan * 1.6f, 24f).toInt()
        var cl = cx; while (cl > max(0, cx - maxSpan) && v.mask[row * v.w + cl].toInt() != 0) cl--
        var cr = cx; while (cr < min(v.w - 1, cx + maxSpan) && v.mask[row * v.w + cr].toInt() != 0) cr++
        if (v.mask[row * v.w + cx.coerceIn(0, v.w - 1)].toInt() == 0) {
            cl = -1; cr = -1
            for (x in max(0, cx - maxSpan)..min(v.w - 1, cx + maxSpan)) {
                if (v.mask[row * v.w + x].toInt() != 0) { if (cl < 0) cl = x; cr = x }
            }
        }
        return cl >= 0 && (cr - cl + 1f) > earSpan * 0.62f
    }

    /** Mid z of the torso/legs at height [y] (arms excluded by |x| < 0.16 m), used to centre side photos. */
    private fun sectionCentreZ(pos: FloatArray, nVerts: Int, y: Float): Float {
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (i in 0 until nVerts) {
            if (abs(pos[i * 3 + 1] - y) < 0.03f && abs(pos[i * 3]) < 0.16f) { lo = min(lo, pos[i * 3 + 2]); hi = max(hi, pos[i * 3 + 2]) }
        }
        return if (hi < lo) 0f else (lo + hi) / 2f
    }
}
