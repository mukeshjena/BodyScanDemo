package com.p2m.bodyscan.human

/**
 * Body-part membership of every render vertex (from the rig's skin weights) plus the posed joints of each limb
 * segment, so photos can be projected limb by limb: an arm texel samples the photo's arm, never the shirt beside it.
 *
 * [w]: nVerts * [G] weights (sum 1 per vertex). [seg]: per group the posed segment [ax, ay, az, bx, by, bz]
 * (null for the torso, which is mapped row by row).
 */
class BodyParts(val nVerts: Int, val w: FloatArray, val seg: Array<FloatArray?>) {

    fun weight(v: Int, g: Int) = w[v * G + g]

    companion object {
        const val G = 13
        const val TORSO = 0
        const val UA_L = 1; const val FA_L = 2; const val HAND_L = 3
        const val UA_R = 4; const val FA_R = 5; const val HAND_R = 6
        const val TH_L = 7; const val SH_L = 8; const val FOOT_L = 9
        const val TH_R = 10; const val SH_R = 11; const val FOOT_R = 12

        fun isArm(g: Int) = g in UA_L..HAND_R
        fun isLeftSide(g: Int) = g == UA_L || g == FA_L || g == HAND_L || g == TH_L || g == SH_L || g == FOOT_L

        /** MediaPipe landmarks (A, B) of each group for the person's left / right limb; -1 = none (B: hand mid of 17/19). */
        fun landmarks(g: Int, left: Boolean): IntArray = when (g) {
            UA_L, UA_R -> if (left) intArrayOf(11, 13) else intArrayOf(12, 14)
            FA_L, FA_R -> if (left) intArrayOf(13, 15) else intArrayOf(14, 16)
            HAND_L, HAND_R -> if (left) intArrayOf(15, 17, 19) else intArrayOf(16, 18, 20)
            TH_L, TH_R -> if (left) intArrayOf(23, 25) else intArrayOf(24, 26)
            SH_L, SH_R -> if (left) intArrayOf(25, 27) else intArrayOf(26, 28)
            FOOT_L, FOOT_R -> if (left) intArrayOf(27, 31) else intArrayOf(28, 32)
            else -> intArrayOf()
        }

        internal fun groupOf(name: String): Int {
            val l = name.endsWith(".L"); val r = name.endsWith(".R")
            if (!l && !r) return TORSO
            fun pick(a: Int, b: Int) = if (l) a else b
            return when {
                name.startsWith("upperarm") -> pick(UA_L, UA_R)
                name.startsWith("lowerarm") -> pick(FA_L, FA_R)
                name.startsWith("wrist") || name.startsWith("finger") || name.startsWith("metacarpal") -> pick(HAND_L, HAND_R)
                name.startsWith("upperleg") -> pick(TH_L, TH_R)
                name.startsWith("lowerleg") -> pick(SH_L, SH_R)
                name.startsWith("foot") || name.startsWith("toe") -> pick(FOOT_L, FOOT_R)
                else -> TORSO
            }
        }

        /** [posed]: the posed rows (vertices + joint anchors) from [HumanPoser.pose]. */
        fun build(body: HumanBody, posed: FloatArray): BodyParts {
            val rig = body.rig
            val nV = body.vertexCount
            val boneGroup = IntArray(rig.size) { groupOf(rig.names[it]) }
            val w = FloatArray(nV * G)
            for (v in 0 until nV) {
                var s = 0f
                for (k in 0 until 4) {
                    val wt = rig.skinW[v * 4 + k]
                    if (wt <= 0f) continue
                    w[v * G + boneGroup[rig.skinIdx[v * 4 + k].toInt() and 0xFF]] += wt; s += wt
                }
                if (s > 1e-6f) for (g in 0 until G) w[v * G + g] /= s else w[v * G + TORSO] = 1f
            }
            fun h(b: String) = HumanPoser.headOf(body, posed, b)
            fun mid(a: FloatArray?, b: FloatArray?) = if (a == null || b == null) null else FloatArray(3) { (a[it] + b[it]) / 2f }
            fun seg(a: FloatArray?, b: FloatArray?) = if (a == null || b == null) null else floatArrayOf(a[0], a[1], a[2], b[0], b[1], b[2])
            val s = arrayOfNulls<FloatArray>(G)
            for ((side, base) in listOf("L" to 0, "R" to 3)) {
                s[UA_L + base] = seg(h("upperarm01.$side"), h("lowerarm01.$side"))
                s[FA_L + base] = seg(h("lowerarm01.$side"), h("wrist.$side"))
                s[HAND_L + base] = seg(h("wrist.$side"), mid(h("finger2-1.$side"), h("finger5-1.$side")))
            }
            for ((side, base) in listOf("L" to 0, "R" to 3)) {
                s[TH_L + base] = seg(h("upperleg01.$side"), h("lowerleg01.$side"))
                s[SH_L + base] = seg(h("lowerleg01.$side"), h("foot.$side"))
                s[FOOT_L + base] = seg(h("foot.$side"), HumanPoser.tailOf(body, posed, "foot.$side"))
            }
            // MakeHuman skins the lats / armpit / chest side partly to the upper-arm bones. Those vertices are torso
            // surface (they carry the shirt, not the arm): move the arm weight of anything clearly outside the upper
            // arm's own radius back to the torso.
            for (g in intArrayOf(UA_L, UA_R)) {
                val sg = s[g] ?: continue
                val ax = sg[0]; val ay = sg[1]; val az = sg[2]
                val ex = sg[3] - ax; val ey = sg[4] - ay; val ez = sg[5] - az
                val l2 = ex * ex + ey * ey + ez * ez
                if (l2 < 1e-6f) continue
                fun tAndDist(v: Int): FloatArray {
                    val qx = posed[v * 3] - ax; val qy = posed[v * 3 + 1] - ay; val qz = posed[v * 3 + 2] - az
                    val t = (qx * ex + qy * ey + qz * ez) / l2
                    val cx = qx - t * ex; val cy = qy - t * ey; val cz = qz - t * ez
                    return floatArrayOf(t, kotlin.math.sqrt(cx * cx + cy * cy + cz * cz))
                }
                val radii = ArrayList<Float>()
                for (v in 0 until nV) if (w[v * G + g] > 0.9f) { val td = tAndDist(v); if (td[0] in 0.35f..0.75f) radii.add(td[1]) }
                if (radii.size < 20) continue
                radii.sort()
                val r = radii[(radii.size * 0.8f).toInt()]
                for (v in 0 until nV) {
                    val wa = w[v * G + g]
                    if (wa <= 0f) continue
                    val td = tAndDist(v)
                    if (td[0] > 0.6f) continue
                    val k = ((td[1] - 1.1f * r) / (0.35f * r)).coerceIn(0f, 1f)
                    if (k <= 0f) continue
                    w[v * G + g] = wa * (1f - k); w[v * G + TORSO] += wa * k
                }
            }
            return BodyParts(nV, w, s)
        }
    }
}
