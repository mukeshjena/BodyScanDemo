package com.p2m.bodyscan.human

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Row-major 3x3 rotation matrix. */
class Rot(val m: FloatArray) {
    operator fun times(o: Rot): Rot {
        val r = FloatArray(9)
        for (i in 0..2) for (j in 0..2) r[i * 3 + j] = m[i * 3] * o.m[j] + m[i * 3 + 1] * o.m[3 + j] + m[i * 3 + 2] * o.m[6 + j]
        return Rot(r)
    }

    fun apply(x: Float, y: Float, z: Float) = floatArrayOf(
        m[0] * x + m[1] * y + m[2] * z, m[3] * x + m[4] * y + m[5] * z, m[6] * x + m[7] * y + m[8] * z,
    )

    companion object {
        val IDENTITY get() = Rot(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))

        /** Smallest rotation taking direction a onto direction b (need not be normalised). */
        fun between(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): Rot {
            val la = sqrt(ax * ax + ay * ay + az * az); val lb = sqrt(bx * bx + by * by + bz * bz)
            if (la < 1e-6f || lb < 1e-6f) return IDENTITY
            val a = floatArrayOf(ax / la, ay / la, az / la); val b = floatArrayOf(bx / lb, by / lb, bz / lb)
            val cx = a[1] * b[2] - a[2] * b[1]; val cy = a[2] * b[0] - a[0] * b[2]; val cz = a[0] * b[1] - a[1] * b[0]
            val s = sqrt(cx * cx + cy * cy + cz * cz)
            val dot = (a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1f, 1f)
            if (s < 1e-6f) return IDENTITY
            return axisAngle(cx / s, cy / s, cz / s, acos(dot))
        }

        fun axisAngle(x: Float, y: Float, z: Float, rad: Float): Rot {
            val c = cos(rad); val s = sin(rad); val t = 1f - c
            return Rot(floatArrayOf(
                t * x * x + c, t * x * y - s * z, t * x * z + s * y,
                t * x * y + s * z, t * y * y + c, t * y * z - s * x,
                t * x * z - s * y, t * y * z + s * x, t * z * z + c,
            ))
        }
    }
}

/**
 * Linear-blend skinning on the MakeHuman rig. Each bone rotates about its (morphed) head joint. Rotations are given
 * as "aim" requests (world direction the bone's head->tail axis should point to), so poses derived from a photo need
 * no knowledge of bone roll or local axes. Children inherit their parent's motion.
 */
object HumanPoser {
    /**
     * [aim]: bone name -> world direction. [spanEnd]: bone name -> another bone whose head defines this bone's rest
     * direction end (e.g. upperarm01.L -> wrist.L so the whole arm is aimed at once).
     */
    fun pose(
        body: HumanBody,
        rest: FloatArray,
        aim: Map<String, FloatArray>,
        spanEnd: Map<String, String> = emptyMap(),
        levelAcross: Map<String, Pair<String, String>> = emptyMap(),
    ): FloatArray {
        val rig = body.rig
        val nV = body.vertexCount
        fun anchor(i: Int) = floatArrayOf(rest[(nV + i) * 3], rest[(nV + i) * 3 + 1], rest[(nV + i) * 3 + 2])
        val rot = Array(rig.size) { Rot.IDENTITY }
        val trn = Array(rig.size) { floatArrayOf(0f, 0f, 0f) }
        for (b in 0 until rig.size) {
            val h = anchor(rig.head[b])
            val p = rig.parent[b]
            val parentRot = if (p >= 0) rot[p] else Rot.IDENTITY
            val rb = aim[rig.names[b]]?.let { d ->
                var tail = anchor(rig.tail[b])
                spanEnd[rig.names[b]]?.let { e -> rig.index[e]?.let { ei -> tail = anchor(rig.head[ei]) } }
                val cur = parentRot.apply(tail[0] - h[0], tail[1] - h[1], tail[2] - h[2])
                var r = Rot.between(cur[0], cur[1], cur[2], d[0], d[1], d[2]) * parentRot
                // Remove unwanted pronation/supination twist about the aim axis by leveling a cross-axis joint pair horizontally.
                levelAcross[rig.names[b]]?.let { (bA, bB) ->
                    val iA = rig.index[bA]; val iB = rig.index[bB]
                    val dl = sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
                    if (iA != null && iB != null && dl > 1e-6f) {
                        val u = floatArrayOf(d[0] / dl, d[1] / dl, d[2] / dl)
                        val pA = anchor(rig.head[iA]); val pB = anchor(rig.head[iB])
                        val v = r.apply(pB[0] - pA[0], pB[1] - pA[1], pB[2] - pA[2])
                        val dot = v[0] * u[0] + v[1] * u[1] + v[2] * u[2]
                        val px = v[0] - dot * u[0]; val py = v[1] - dot * u[1]; val pz = v[2] - dot * u[2]
                        val hl = sqrt(px * px + pz * pz)
                        if (hl > 1e-4f) {
                            r = Rot.between(px, py, pz, px, 0f, pz) * r
                        }
                    }
                }
                r
            } ?: parentRot
            // head position after the parent's motion; the bone rotates about it
            val hp = if (p >= 0) {
                val r = rot[p].apply(h[0], h[1], h[2]); floatArrayOf(r[0] + trn[p][0], r[1] + trn[p][1], r[2] + trn[p][2])
            } else h
            val rh = rb.apply(h[0], h[1], h[2])
            rot[b] = rb
            trn[b] = floatArrayOf(hp[0] - rh[0], hp[1] - rh[1], hp[2] - rh[2])
        }
        val out = rest.copyOf()
        // joint anchors follow their bones too (head: parent's motion, tail: the bone's own), so headOf/tailOf on the
        // posed array give posed joints
        for (b in 0 until rig.size) {
            val t = anchor(rig.tail[b])
            val rt = rot[b].apply(t[0], t[1], t[2])
            val ti = (nV + rig.tail[b]) * 3
            out[ti] = rt[0] + trn[b][0]; out[ti + 1] = rt[1] + trn[b][1]; out[ti + 2] = rt[2] + trn[b][2]
        }
        for (b in 0 until rig.size) {
            val h = anchor(rig.head[b]); val r = rot[b].apply(h[0], h[1], h[2]); val hi = (nV + rig.head[b]) * 3
            out[hi] = r[0] + trn[b][0]; out[hi + 1] = r[1] + trn[b][1]; out[hi + 2] = r[2] + trn[b][2]
        }
        for (v in 0 until nV) {
            var x = 0f; var y = 0f; var z = 0f
            val px = rest[v * 3]; val py = rest[v * 3 + 1]; val pz = rest[v * 3 + 2]
            for (k in 0 until 4) {
                val w = rig.skinW[v * 4 + k]
                if (w <= 0f) continue
                val b = rig.skinIdx[v * 4 + k].toInt() and 0xFF
                val r = rot[b].apply(px, py, pz)
                x += w * (r[0] + trn[b][0]); y += w * (r[1] + trn[b][1]); z += w * (r[2] + trn[b][2])
            }
            out[v * 3] = x; out[v * 3 + 1] = y; out[v * 3 + 2] = z
        }
        return out
    }

    fun headOf(body: HumanBody, rest: FloatArray, bone: String): FloatArray? = body.rig.index[bone]?.let { b ->
        val a = body.vertexCount + body.rig.head[b]; floatArrayOf(rest[a * 3], rest[a * 3 + 1], rest[a * 3 + 2])
    }

    fun tailOf(body: HumanBody, rest: FloatArray, bone: String): FloatArray? = body.rig.index[bone]?.let { b ->
        val a = body.vertexCount + body.rig.tail[b]; floatArrayOf(rest[a * 3], rest[a * 3 + 1], rest[a * 3 + 2])
    }
}

/** Convenience poses. */
object HumanPosing {
    /**
     * Lowers both arms from the T-pose so each arm makes [leftDeg] / [rightDeg] degrees with the vertical in the
     * front plane (0 = hanging straight down, 90 = T-pose). "Left"/"right" are the avatar's own sides.
     * Aims upper arm and forearm separately so elbows sit naturally (no backward-jutting rest-bend artifact),
     * gently relaxes splayed fingers, and brings legs to a natural standing stance when [legLeftDeg] / [legRightDeg]
     * are provided.
     */
    fun armsDown(
        body: HumanBody,
        rest: FloatArray,
        leftDeg: Float,
        rightDeg: Float,
        foreLeftDeg: Float = leftDeg,
        foreRightDeg: Float = rightDeg,
        legLeftDeg: Float? = null,
        legRightDeg: Float? = null,
    ): FloatArray {
        val aim = HashMap<String, FloatArray>()
        val span = HashMap<String, String>()
        for ((side, uaDeg, faDeg) in listOf(
            Triple("L", leftDeg, foreLeftDeg),
            Triple("R", rightDeg, foreRightDeg),
        )) {
            val head = HumanPoser.headOf(body, rest, "upperarm01.$side") ?: continue
            val sign = if (head[0] >= 0f) 1f else -1f
            val ua = Math.toRadians(uaDeg.toDouble()).toFloat()
            val fa = Math.toRadians(faDeg.toDouble()).toFloat()
            // Upper arm hangs nearly straight down in Z; forearm angles gently forward (~7 deg) so elbows never jut back.
            aim["upperarm01.$side"] = floatArrayOf(sign * kotlin.math.sin(ua), -kotlin.math.cos(ua), 0.02f)
            span["upperarm01.$side"] = "lowerarm01.$side"
            aim["lowerarm01.$side"] = floatArrayOf(sign * kotlin.math.sin(fa), -kotlin.math.cos(fa), 0.13f)
            span["lowerarm01.$side"] = "wrist.$side"
            // Relax hand and gently curl fingers toward the palm (-sign X = inward toward thigh) so fingers are not splayed claws.
            val handOut = sign * kotlin.math.sin(fa) * 0.5f
            aim["wrist.$side"] = floatArrayOf(handOut, -1f, 0.08f)
            span["wrist.$side"] = "finger3-1.$side"
            for (f in 2..5) {
                val splayZ = (3 - f) * 0.05f
                aim["finger$f-1.$side"] = floatArrayOf(-sign * 0.16f, -0.98f, 0.06f + splayZ)
                aim["finger$f-2.$side"] = floatArrayOf(-sign * 0.36f, -0.92f, 0.04f + splayZ * 0.5f)
                aim["finger$f-3.$side"] = floatArrayOf(-sign * 0.52f, -0.84f, 0.02f)
            }
            // Thumb relaxes forward/down alongside the index finger instead of sticking straight out.
            aim["finger1-1.$side"] = floatArrayOf(-sign * 0.25f, -0.78f, 0.57f)
            aim["finger1-2.$side"] = floatArrayOf(-sign * 0.22f, -0.88f, 0.42f)
        }
        val levelAcross = HashMap<String, Pair<String, String>>()
        if (legLeftDeg != null && legRightDeg != null) {
            for ((side, deg) in listOf("L" to legLeftDeg, "R" to legRightDeg)) {
                val head = HumanPoser.headOf(body, rest, "upperleg01.$side") ?: continue
                val sign = if (head[0] >= 0f) 1f else -1f
                val a = Math.toRadians(deg.toDouble()).toFloat()
                aim["upperleg01.$side"] = floatArrayOf(sign * kotlin.math.sin(a), -kotlin.math.cos(a), 0.02f)
                span["upperleg01.$side"] = "foot.$side"
                // Preserve the morphed foot's natural rest pitch (dy, dz) while aligning yaw forward and leveling inner-vs-outer ball roll.
                val fh = HumanPoser.headOf(body, rest, "foot.$side")
                val ft = HumanPoser.tailOf(body, rest, "foot.$side")
                if (fh != null && ft != null) {
                    aim["foot.$side"] = floatArrayOf(0f, ft[1] - fh[1], ft[2] - fh[2])
                    levelAcross["foot.$side"] = "toe1-1.$side" to "toe5-1.$side"
                }
                // Keep big toe (hallux) resting horizontally rather than pitching upward off the sole.
                aim["toe1-1.$side"] = floatArrayOf(0f, -0.02f, 1f)
                aim["toe1-2.$side"] = floatArrayOf(0f, -0.04f, 1f)
            }
        }
        val posed = HumanPoser.pose(body, rest, aim, span, levelAcross)
        if (legLeftDeg != null && legRightDeg != null) {
            var minY = Float.MAX_VALUE
            for (i in 1 until body.vertexCount * 3 step 3) if (posed[i] < minY) minY = posed[i]
            for (i in 1 until posed.size step 3) posed[i] -= minY
        }
        return posed
    }
}
