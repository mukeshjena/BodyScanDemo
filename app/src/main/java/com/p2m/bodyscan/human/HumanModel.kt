package com.p2m.bodyscan.human

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Parametric human body built from the CC0 MakeHuman base mesh + targets (see tools/bake_human.py and
 * docs/third_party). Pure Kotlin (no Android types) so it is unit-testable on the JVM.
 *
 * Coordinates: metres, y up (feet at the minimum y), +z = front of the body, arms out to the sides (T/A pose).
 */
class HumanAssets(
    val basePositions: FloatArray,      // xyz per render vertex
    val uvs: FloatArray,                // uv per render vertex (v up, OBJ convention)
    val indices: IntArray,
    private val targetIndex: Map<String, Int>,
    private val targetDeltas: Array<ShortArray>,   // float16 xyz per row (render vertices, then rig anchors)
    val rig: Rig,
    val anchorBase: FloatArray,
) {
    val vertexCount get() = basePositions.size / 3
    val rowCount get() = vertexCount + anchorBase.size / 3
    fun hasTarget(name: String) = targetIndex.containsKey(name)
    fun delta(name: String): ShortArray? = targetIndex[name]?.let { targetDeltas[it] }

    /** For every vertex: the first vertex sharing its position (welds UV seams so normals stay smooth). */
    val weldRoot: IntArray by lazy {
        val map = HashMap<Long, Int>(vertexCount * 2)
        IntArray(vertexCount) { i ->
            fun q(v: Float) = Math.round(v * 20000f).toLong() and 0x1FFFFF
            val key = (q(basePositions[i * 3]) shl 42) or (q(basePositions[i * 3 + 1]) shl 21) or q(basePositions[i * 3 + 2])
            map.getOrPut(key) { i }
        }
    }

    companion object {
        fun load(mesh: InputStream, targets: InputStream): HumanAssets {
            val m = ByteBuffer.wrap(mesh.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            m.int   // magic "HMSH"
            val nV = m.int; val nT = m.int
            val pos = FloatArray(nV * 3).also { m.asFloatBuffer().get(it); m.position(m.position() + it.size * 4) }
            val uv = FloatArray(nV * 2).also { m.asFloatBuffer().get(it); m.position(m.position() + it.size * 4) }
            val idx = IntArray(nT * 3).also { m.asIntBuffer().get(it); m.position(m.position() + it.size * 4) }
            val nA = m.int
            val anchors = FloatArray(nA * 3).also { m.asFloatBuffer().get(it); m.position(m.position() + it.size * 4) }
            val nB = m.int
            val boneNames = ArrayList<String>(nB); val parent = IntArray(nB); val head = IntArray(nB); val tail = IntArray(nB)
            for (b in 0 until nB) {
                val len = m.short.toInt() and 0xFFFF
                val bytes = ByteArray(len); m.get(bytes); boneNames.add(String(bytes, Charsets.UTF_8))
                parent[b] = m.int; head[b] = m.int; tail[b] = m.int
            }
            val skinIdx = ByteArray(nV * 4).also { m.get(it) }
            val skinW = FloatArray(nV * 4).also { m.asFloatBuffer().get(it) }
            val rig = Rig(boneNames.toTypedArray(), parent, head, tail, skinIdx, skinW)

            val t = ByteBuffer.wrap(targets.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            t.int
            val count = t.int; val tv = t.int
            require(tv == nV + nA) { "target rows $tv != mesh+anchors ${nV + nA}" }
            val tnames = ArrayList<String>(count)
            repeat(count) {
                val len = t.short.toInt() and 0xFFFF
                val b = ByteArray(len); t.get(b); tnames.add(String(b, Charsets.UTF_8))
            }
            val deltas = Array(count) { ShortArray((nV + nA) * 3).also { a -> t.asShortBuffer().get(a); t.position(t.position() + a.size * 2) } }
            return HumanAssets(pos, uv, idx, tnames.withIndex().associate { it.value to it.index }, deltas, rig, anchors)
        }
    }
}

/** Shape parameters. gender 0 = female .. 1 = male; muscle/weight/height 0..1 with 0.5 = average. */
data class HumanParams(
    val gender: Float = 0.5f,
    val muscle: Float = 0.5f,
    val weight: Float = 0.5f,
    val height: Float = 0.5f,
    val measures: Map<String, Float> = emptyMap(),     // waist, hips, bust, underbust, shoulder, belly ... each -1..1
    /** Extra mass beyond the shipped "maxweight" shape: belly + torso/hip depth and width, extrapolated (0 = none). */
    val bulk: Float = 0f,
) {
    fun withMeasure(key: String, v: Float) = copy(measures = measures + (key to v.coerceIn(-1f, 1f)))
}

class HumanBody(private val assets: HumanAssets) {
    companion object {
        const val WEIGHT_MAX = 1.5f
        const val BULK_MAX = 3f
        // "belly" is MakeHuman's stomach-pregnant target: only a little of it, or heavy bodies get a balloon belly
        private val BULK = mapOf("waist" to 0.6f, "torsodepth" to 0.45f, "torsowidth" to 0.35f, "bust" to 0.3f, "hipwidth" to 0.25f, "hipdepth" to 0.25f, "belly" to 0.15f)
    }
    val vertexCount get() = assets.vertexCount
    val indices get() = assets.indices
    val uvs get() = assets.uvs

    /** Evaluates the body for [p]. Returns xyz positions in metres with the feet resting on y = 0. */
    fun evaluate(p: HumanParams): FloatArray {
        val out = FloatArray(assets.rowCount * 3)
        System.arraycopy(assets.basePositions, 0, out, 0, assets.basePositions.size)
        System.arraycopy(assets.anchorBase, 0, out, assets.basePositions.size, assets.anchorBase.size)
        val g = p.gender.coerceIn(0f, 1f)
        val wg = mapOf("female" to 1f - g, "male" to g)
        // weight may extrapolate beyond the shipped maxweight target (up to 1.5 = twice its delta) for heavier people
        fun three(v: Float, lo: String, mid: String, hi: String, maxV: Float = 1f): Map<String, Float> {
            val x = v.coerceIn(0f, maxV)
            val l = max(0f, (0.5f - x) * 2f); val h = max(0f, (x - 0.5f) * 2f)
            return mapOf(lo to l, mid to max(0f, 1f - l - h), hi to h)
        }
        val wm = three(p.muscle, "minmuscle", "averagemuscle", "maxmuscle")
        val ww = three(p.weight, "minweight", "averageweight", "maxweight", WEIGHT_MAX)
        val h = p.height.coerceIn(0f, 1f)
        val wh = mapOf("minheight" to max(0f, (0.5f - h) * 2f), "maxheight" to max(0f, (h - 0.5f) * 2f))

        for ((gn, gv) in wg) for ((mn, mv) in wm) for ((wn, wv) in ww) {
            val base = gv * mv * wv
            if (base > 1e-4f) {
                add(out, assets.delta("U/$gn/$mn/$wn"), base)
                for ((hn, hv) in wh) if (hv > 1e-4f) add(out, assets.delta("H/$gn/$mn/$wn/$hn"), base * hv)
            }
        }
        val race = 1f / 3f
        for (r in listOf("african", "asian", "caucasian")) for ((gn, gv) in wg) add(out, assets.delta("R/$r/$gn"), race * gv)
        for ((k, v) in p.measures) {
            if (v > 0f) add(out, assets.delta("M/$k/incr"), v) else if (v < 0f) add(out, assets.delta("M/$k/decr"), -v)
        }
        if (p.bulk > 0f) for ((k, c) in BULK) add(out, assets.delta("M/$k/incr"), p.bulk * c)
        // feet on the ground
        var minY = Float.MAX_VALUE
        for (i in 1 until vertexCount * 3 step 3) minY = min(minY, out[i])
        for (i in 1 until out.size step 3) out[i] -= minY
        return out
    }

    val rig get() = assets.rig

    private fun add(out: FloatArray, d: ShortArray?, w: Float) {
        if (d == null || w == 0f) return
        val lut = HALF_LUT
        for (i in out.indices) {
            val s = d[i].toInt() and 0xFFFF
            if (s != 0) out[i] += lut[s] * w
        }
    }

    /** Smooth vertex normals (UV seams welded). */
    fun normals(pos: FloatArray): FloatArray {
        val n = FloatArray(vertexCount * 3)
        val root = assets.weldRoot
        val idx = assets.indices
        var t = 0
        while (t < idx.size) {
            val a = idx[t]; val b = idx[t + 1]; val c = idx[t + 2]
            val ux = pos[b * 3] - pos[a * 3]; val uy = pos[b * 3 + 1] - pos[a * 3 + 1]; val uz = pos[b * 3 + 2] - pos[a * 3 + 2]
            val vx = pos[c * 3] - pos[a * 3]; val vy = pos[c * 3 + 1] - pos[a * 3 + 1]; val vz = pos[c * 3 + 2] - pos[a * 3 + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx   // area-weighted
            for (v in intArrayOf(a, b, c)) { val r = root[v] * 3; n[r] += nx; n[r + 1] += ny; n[r + 2] += nz }
            t += 3
        }
        for (i in 0 until vertexCount) {
            val r = root[i] * 3
            val l = sqrt(n[r] * n[r] + n[r + 1] * n[r + 1] + n[r + 2] * n[r + 2]).let { if (it < 1e-12f) 1f else it }
            n[i * 3] = n[r] / l; n[i * 3 + 1] = n[r + 1] / l; n[i * 3 + 2] = n[r + 2] / l
        }
        return n
    }

    // ------------------------------------------------------------------ measurements

    fun heightM(pos: FloatArray): Float { var mx = 0f; for (i in 1 until vertexCount * 3 step 3) mx = max(mx, pos[i]); return mx }

    /** Enclosed volume in litres via the divergence theorem (open mouth/eye holes make this approximate). */
    fun volumeLitres(pos: FloatArray): Float {
        val idx = assets.indices
        var v = 0.0
        var t = 0
        while (t < idx.size) {
            val a = idx[t] * 3; val b = idx[t + 1] * 3; val c = idx[t + 2] * 3
            v += (pos[a] * (pos[b + 1] * pos[c + 2] - pos[b + 2] * pos[c + 1]) -
                pos[a + 1] * (pos[b] * pos[c + 2] - pos[b + 2] * pos[c]) +
                pos[a + 2] * (pos[b] * pos[c + 1] - pos[b + 1] * pos[c])) / 6.0
            t += 3
        }
        return (abs(v) * 1000.0).toFloat()
    }

    /** Perimeter (m) of the convex outline of the largest section of the body at height [y] (arms/legs excluded when separate). */
    fun girth(pos: FloatArray, y: Float, maxGapX: Float = 0.045f): Float {
        val xs = ArrayList<Float>(); val zs = ArrayList<Float>()
        val idx = assets.indices
        var t = 0
        while (t < idx.size) {
            val i0 = idx[t] * 3; val i1 = idx[t + 1] * 3; val i2 = idx[t + 2] * 3
            val y0 = pos[i0 + 1]; val y1 = pos[i1 + 1]; val y2 = pos[i2 + 1]
            if (!((y0 < y && y1 < y && y2 < y) || (y0 >= y && y1 >= y && y2 >= y))) {
                fun edge(a: Int, ya: Float, b: Int, yb: Float) {
                    if ((ya < y) != (yb < y)) {
                        val f = (y - ya) / (yb - ya)
                        xs.add(pos[a] + (pos[b] - pos[a]) * f); zs.add(pos[a + 2] + (pos[b + 2] - pos[a + 2]) * f)
                    }
                }
                edge(i0, y0, i1, y1); edge(i1, y1, i2, y2); edge(i2, y2, i0, y0)
            }
            t += 3
        }
        if (xs.size < 3) return 0f
        // cluster by gaps along x, keep the cluster with the largest hull perimeter
        val order = xs.indices.sortedBy { xs[it] }
        var best = 0f
        var start = 0
        for (k in 1..order.size) {
            if (k == order.size || xs[order[k]] - xs[order[k - 1]] > maxGapX) {
                val cluster = order.subList(start, k)
                if (cluster.size >= 3) best = max(best, hullPerimeter(cluster.map { xs[it] }, cluster.map { zs[it] }))
                start = k
            }
        }
        return best
    }

    private fun hullPerimeter(x: List<Float>, z: List<Float>): Float {
        val pts = x.indices.map { floatArrayOf(x[it], z[it]) }.sortedWith(compareBy({ it[0] }, { it[1] }))
        fun cross(o: FloatArray, a: FloatArray, b: FloatArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val hull = ArrayList<FloatArray>()
        for (p in pts) { while (hull.size >= 2 && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0) hull.removeAt(hull.size - 1); hull.add(p) }
        val lower = hull.size + 1
        for (p in pts.asReversed().drop(1)) { while (hull.size >= lower && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0) hull.removeAt(hull.size - 1); hull.add(p) }
        var per = 0f
        for (i in 0 until hull.size - 1) { val dx = hull[i + 1][0] - hull[i][0]; val dz = hull[i + 1][1] - hull[i][1]; per += sqrt(dx * dx + dz * dz) }
        return per
    }

    /** Max girth walking up from the waist until the section suddenly widens (arms joining at the armpit). */
    private fun scanChest(pos: FloatArray, h: Float): Pair<Float, Float> {
        var best = 0f; var bestY = 0.72f * h; var prev = 0f
        var f = 0.66f
        while (f <= 0.80f) {
            val g = girth(pos, f * h)
            if (prev > 0f && g > prev * 1.10f) break
            if (g > best) { best = g; bestY = f * h }
            prev = g; f += 0.005f
        }
        return best to bestY
    }

    /** Chest (max girth), waist (min girth) and hip (max girth) of the torso, searched in fixed height bands. */
    fun torsoGirths(pos: FloatArray): TorsoGirths {
        val h = heightM(pos)
        fun scan(f0: Float, f1: Float, wantMax: Boolean): Pair<Float, Float> {
            var bestY = f0 * h; var best = if (wantMax) -1f else Float.MAX_VALUE
            var f = f0
            while (f <= f1) {
                // 0.08 m still spans wide belly quads, but never bridges the 15-25 cm air gap to the T-pose arms on heavy bodies.
                val g = girth(pos, f * h, maxGapX = 0.08f)
                if (g > 0f && ((wantMax && g > best) || (!wantMax && g < best))) { best = g; bestY = f * h }
                f += 0.006f
            }
            return best to bestY
        }
        val (chest, cy) = scanChest(pos, h)
        val (waist, wy) = scan(0.590f, 0.680f, false)
        val (hip, hy) = scan(0.490f, 0.565f, true)
        return TorsoGirths(chest, waist, hip, cy, wy, hy)
    }

    /** Full frontal width & depth [widthM, depthM] of the torso cluster (excluding arms) at height [y]. */
    fun torsoExtent(pos: FloatArray, y: Float): FloatArray {
        val xs = ArrayList<Float>(); val zs = ArrayList<Float>()
        val idx = assets.indices
        var t = 0
        while (t < idx.size) {
            val i0 = idx[t] * 3; val i1 = idx[t + 1] * 3; val i2 = idx[t + 2] * 3
            val y0 = pos[i0 + 1]; val y1 = pos[i1 + 1]; val y2 = pos[i2 + 1]
            if (!((y0 < y && y1 < y && y2 < y) || (y0 >= y && y1 >= y && y2 >= y))) {
                fun edge(a: Int, ya: Float, b: Int, yb: Float) {
                    if ((ya < y) != (yb < y)) {
                        val f = (y - ya) / (yb - ya)
                        xs.add(pos[a] + (pos[b] - pos[a]) * f); zs.add(pos[a + 2] + (pos[b + 2] - pos[a + 2]) * f)
                    }
                }
                edge(i0, y0, i1, y1); edge(i1, y1, i2, y2); edge(i2, y2, i0, y0)
            }
            t += 3
        }
        if (xs.size < 3) return floatArrayOf(0f, 0f)
        val order = xs.indices.sortedBy { xs[it] }
        var bestSpan = 0f; var bestD = 0f; var start = 0
        val maxY = pos.maxYApprox(assets.vertexCount)
        val gapLimit = if (y < 0.74f * maxY) 0.08f else 0.045f
        for (k in 1..order.size) {
            if (k == order.size || xs[order[k]] - xs[order[k - 1]] > gapLimit) {
                val c = order.subList(start, k)
                if (c.size >= 3) {
                    var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE
                    var z0 = Float.MAX_VALUE; var z1 = -Float.MAX_VALUE
                    for (i in c) { x0 = min(x0, xs[i]); x1 = max(x1, xs[i]); z0 = min(z0, zs[i]); z1 = max(z1, zs[i]) }
                    if (x1 - x0 > bestSpan) { bestSpan = x1 - x0; bestD = z1 - z0 }
                }
                start = k
            }
        }
        return floatArrayOf(bestSpan, bestD)
    }

    private fun FloatArray.maxYApprox(nVerts: Int): Float {
        var mx = 0f; for (i in 1 until nVerts * 3 step 3) if (this[i] > mx) mx = this[i]; return mx
    }

    /**
     * Bridges MakeHuman's hollow recessed eye sockets and deep inner-lip groove onto a gentle convex facial contour
     * so eyes and mouths look solid and lifelike from front, 3/4 and profile angles instead of sunken holes.
     */
    fun refineFacialSockets(pos: FloatArray) {
        val n = vertexCount
        val eL = HumanPoser.headOf(this, pos, "eye.L") ?: return
        val eR = HumanPoser.headOf(this, pos, "eye.R") ?: return
        val o1 = HumanPoser.headOf(this, pos, "oris01")
        val o5 = HumanPoser.headOf(this, pos, "oris05")
        val out = pos.copyOf(n * 3)

        // Pre-filter upper-head front vertices once so inner searches are tiny (<150 verts).
        val minY = (eL[1] + eR[1]) * 0.5f - 0.14f
        val headFront = ArrayList<Int>(400)
        for (i in 0 until n) {
            if (pos[i * 3 + 1] >= minY && pos[i * 3 + 2] > -0.02f) headFront.add(i)
        }
        for (eye in arrayOf(eL, eR)) {
            val ex = eye[0]; val ey = eye[1]; val ez = eye[2]
            // Estimate surrounding eyelid/orbital rim forward Z (radius 1.4..2.4 cm around eye center)
            var rimZ = -Float.MAX_VALUE
            var rimCnt = 0; var rimSum = 0f
            for (j in headFront) {
                val dx = pos[j * 3] - ex; val dy = pos[j * 3 + 1] - ey
                val r2 = dx * dx + dy * dy
                if (r2 in (0.015f * 0.015f)..(0.025f * 0.025f) && pos[j * 3 + 2] > ez - 0.01f) {
                    rimSum += pos[j * 3 + 2]; rimCnt++; rimZ = max(rimZ, pos[j * 3 + 2])
                }
            }
            if (rimCnt < 4) continue
            val avgRim = rimSum / rimCnt
            for (i in headFront) {
                val dx = pos[i * 3] - ex; val dy = pos[i * 3 + 1] - ey
                val u = dx / 0.0165f; val v = dy / 0.0105f
                val d2 = u * u + v * v
                if (d2 >= 1f) continue
                val z = pos[i * 3 + 2]
                // Smooth convex eyeball/eyelid dome peaking cleanly forward so orbital rims do not cast dark socket shadows.
                val dome = avgRim + 0.0038f * (1f - d2 * 0.65f)
                if (z < dome) {
                    val w = (1f - d2).let { it * it * (3f - 2f * it) }
                    out[i * 3 + 2] = z + (dome - z) * w * 0.92f
                }
            }
        }
        if (o1 != null && o5 != null) {
            val mx = (o1[0] + o5[0]) * 0.5f; val my = (o1[1] + o5[1]) * 0.5f; val mz = (o1[2] + o5[2]) * 0.5f
            var lipSum = 0f; var lipCnt = 0
            for (j in headFront) {
                val dx = abs(pos[j * 3] - mx); val dy = abs(pos[j * 3 + 1] - my)
                if (dx < 0.028f && dy in 0.004f..0.014f && pos[j * 3 + 2] > mz - 0.015f) {
                    lipSum += pos[j * 3 + 2]; lipCnt++
                }
            }
            if (lipCnt >= 4) {
                val lipBase = lipSum / lipCnt - 0.0015f
                for (i in headFront) {
                    val u = (pos[i * 3] - mx) / 0.024f; val v = (pos[i * 3 + 1] - my) / 0.007f
                    val d2 = u * u + v * v
                    if (d2 < 1f && pos[i * 3 + 2] < lipBase) {
                        val w = 1f - d2
                        out[i * 3 + 2] = pos[i * 3 + 2] + (lipBase - pos[i * 3 + 2]) * w * 0.82f
                    }
                }
            }
        }
        System.arraycopy(out, 0, pos, 0, n * 3)
    }

    /**
     * Softens deep nude-anatomy crevices (gluteal cleft, navel dimple, sharp chest/groin relief) so painted clothing
     * drapes naturally instead of wedging into skin creases. When [wrapShoes], bridges toe valleys into smooth shoes.
     */
    fun smoothClothedAnatomy(pos: FloatArray, wrapShoes: Boolean = false) {
        val h = heightM(pos)
        if (h < 0.5f) return
        val n = vertexCount
        val out = pos.copyOf(n * 3)
        // Collect small region index lists so inner checks are O(region) instead of O(N^2).
        val yLoB = 0.42f * h; val yHiB = 0.56f * h
        val yLoN = 0.54f * h; val yHiN = 0.65f * h
        val yLoC = 0.65f * h; val yHiC = 0.78f * h
        val yLoT = 0.48f * h; val yHiT = 0.71f * h
        val yG0 = 0.42f * h; val yG1 = 0.525f * h
        val buttRef = ArrayList<Int>(400)
        val spineRef = ArrayList<Int>(550)
        val chestLatRef = ArrayList<Int>(550)
        val navelRef = ArrayList<Int>(250)
        val chestRef = ArrayList<Int>(600)
        val footRef = ArrayList<Int>(800)
        val groinRef = ArrayList<Int>(350)
        for (j in 0 until n) {
            val ax = abs(pos[j * 3]); val y = pos[j * 3 + 1]; val z = pos[j * 3 + 2]
            if (y in yLoB..yHiB && ax in 0.045f..0.115f && z < 0f) buttRef.add(j)
            if (y in yLoT..yHiT && ax in 0.042f..0.125f && z < -0.02f) spineRef.add(j)
            if (y in yLoT..yHiT && ax in 0.045f..0.115f && z > 0.03f) chestLatRef.add(j)
            if (y in yLoN..yHiN && ax in 0.03f..0.080f && z > 0.03f) navelRef.add(j)
            if (y in yLoC..yHiC && ax in 0.03f..0.17f && z > 0.035f) chestRef.add(j)
            if (y in 0.000f..0.078f && z > 0.04f) footRef.add(j)
            if (y in yG0..yG1 && ax in 0.055f..0.125f) groinRef.add(j)
        }
        // 1. Bridge gluteal cleft (buttocks): pull recessed centre back vertices toward surrounding cheek envelope.
        for (i in 0 until n) {
            val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
            if (y !in yLoB..yHiB || abs(x) >= 0.075f || z >= -0.01f) continue
            var cheekZ = Float.MAX_VALUE
            for (j in buttRef) {
                if (abs(pos[j * 3 + 1] - y) < 0.018f) cheekZ = min(cheekZ, pos[j * 3 + 2])
            }
            if (cheekZ < -0.02f && z > cheekZ) {
                val wx = 1f - (abs(x) / 0.075f).let { it * it }
                val wy = (min(y - yLoB, yHiB - y) / (0.03f * h)).coerceIn(0f, 1f)
                val targetZ = cheekZ + 0.004f + 0.006f * (abs(x) / 0.075f)
                out[i * 3 + 2] = z + (targetZ - z) * wx * wy * 0.90f
            }
        }
        // 1b. Bridge deep vertebral spine groove & anterior ab/linea-alba valley below upper chest so shirts drape smoothly.
        for (i in 0 until n) {
            val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
            if (y !in yLoT..yHiT || abs(x) >= 0.068f) continue
            if (z < -0.02f) {
                var sumZ = 0f; var cnt = 0
                for (j in spineRef) {
                    if (abs(pos[j * 3 + 1] - y) < 0.016f) { sumZ += pos[j * 3 + 2]; cnt++ }
                }
                if (cnt >= 4) {
                    val avgZ = sumZ / cnt
                    if (z > avgZ) {
                        val w = (1f - abs(x) / 0.068f) * 0.80f
                        out[i * 3 + 2] = z + min(0.014f, (avgZ - z) * w)
                    }
                }
            } else if (z > 0.03f && abs(x) < 0.052f) {
                var sumZ = 0f; var cnt = 0
                for (j in chestLatRef) {
                    if (abs(pos[j * 3 + 1] - y) < 0.012f) { sumZ += pos[j * 3 + 2]; cnt++ }
                }
                if (cnt >= 4) {
                    val avgZ = sumZ / cnt
                    if (z < avgZ) {
                        val w = (1f - abs(x) / 0.052f) * 0.65f
                        out[i * 3 + 2] = z + min(0.010f, (avgZ - z) * w)
                    }
                }
            }
        }
        // 2. Soften navel pit under shirts.
        for (i in 0 until n) {
            val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
            if (y !in yLoN..yHiN || abs(x) >= 0.040f || z <= 0.03f) continue
            var sumZ = 0f; var cnt = 0
            for (j in navelRef) {
                if (abs(pos[j * 3 + 1] - y) < 0.022f) { sumZ += pos[j * 3 + 2]; cnt++ }
            }
            if (cnt >= 4) {
                val avgZ = sumZ / cnt
                if (z < avgZ) {
                    val w = 1f - abs(x) / 0.040f
                    out[i * 3 + 2] = z + (avgZ - z) * w * 0.85f
                }
            }
        }
        // 3. Flatten sharp nipple/areola cones & facet creases on chest so tops drape smoothly without sharp points.
        repeat(5) {
            val cur = out.copyOf(n * 3)
            for (i in 0 until n) {
                val x = cur[i * 3]; val y = cur[i * 3 + 1]; val z = cur[i * 3 + 2]
                if (y !in yLoC..yHiC || abs(x) !in 0.040f..0.155f || z <= 0.04f) continue
                var sumZ = 0f; var cnt = 0
                for (j in chestRef) {
                    val dx = cur[j * 3] - x; val dy = cur[j * 3 + 1] - y
                    val r2 = dx * dx + dy * dy
                    if (r2 in (0.028f * 0.028f)..(0.065f * 0.065f)) { sumZ += cur[j * 3 + 2]; cnt++ }
                }
                if (cnt >= 5) {
                    val avgZ = sumZ / cnt
                    // Peaks (nipple/areola) are capped sharply onto the surrounding mound; creases are gently filled.
                    out[i * 3 + 2] = if (z > avgZ + 0.006f) avgZ + 0.006f else z + (avgZ - z) * 0.45f
                }
            }
        }
        // 3a. Local isotropic Z-smoothing removes any remaining pointy bare-mesh nipple protrusions / areola ring shadows
        // while keeping the overall breast curve.
        repeat(5) {
            val cur = out.copyOf(n * 3)
            for (i in 0 until n) {
                val x = cur[i * 3]; val y = cur[i * 3 + 1]; val z = cur[i * 3 + 2]
                if (y !in (0.66f * h)..(0.77f * h) || abs(x) !in 0.035f..0.155f || z <= 0.04f) continue
                var sumZ = 0f; var cnt = 0
                for (j in chestRef) {
                    if ((cur[j * 3] > 0f) != (x > 0f)) continue
                    val dx = cur[j * 3] - x; val dy = cur[j * 3 + 1] - y
                    if (dx * dx + dy * dy < 0.032f * 0.032f) { sumZ += cur[j * 3 + 2]; cnt++ }
                }
                if (cnt >= 4) out[i * 3 + 2] = z + (sumZ / cnt - z) * 0.62f
            }
        }
        // 3b. Gentle smoothing of the anterior torso so ribcage / rectus-abdominis grooves don't read through shirts.
        run {
            val yA0 = 0.53f * h; val yA1 = 0.74f * h
            val abd = ArrayList<Int>(1500)
            for (j in 0 until n) {
                val px = out[j * 3]; val py = out[j * 3 + 1]; val pz = out[j * 3 + 2]
                if (py in yA0..yA1 && abs(px) < 0.14f && pz > 0.03f) abd.add(j)
            }
            repeat(2) {
                val cur = out.copyOf(n * 3)
                for (i in abd) {
                    val x = cur[i * 3]; val y = cur[i * 3 + 1]; val z = cur[i * 3 + 2]
                    var sumZ = 0f; var cnt = 0
                    for (j in abd) {
                        val dx = cur[j * 3] - x; val dy = cur[j * 3 + 1] - y
                        if (dx * dx + dy * dy < 0.030f * 0.030f) { sumZ += cur[j * 3 + 2]; cnt++ }
                    }
                    if (cnt >= 5) out[i * 3 + 2] = z + (sumZ / cnt - z) * 0.40f
                }
            }
        }
        run {
            val cur = out.copyOf(n * 3)
            for (i in 0 until n) {
                val x = cur[i * 3]; val y = cur[i * 3 + 1]; val z = cur[i * 3 + 2]
                if (y !in (0.67f * h)..(0.76f * h) || abs(x) !in 0.055f..0.145f || z <= 0.06f) continue
                var sy = 0f; var sz = 0f; var cnt = 0
                for (j in chestRef) {
                    if ((cur[j * 3] > 0f) != (x > 0f)) continue
                    val dx = cur[j * 3] - x; val dy = cur[j * 3 + 1] - y
                    if (dx * dx + dy * dy < 0.022f * 0.022f) {
                        sy += cur[j * 3 + 1]; sz += cur[j * 3 + 2]; cnt++
                    }
                }
                if (cnt >= 4) {
                    out[i * 3 + 1] = y + (sy / cnt - y) * 0.45f
                    out[i * 3 + 2] = z + (sz / cnt - z) * 0.65f
                }
            }
        }
        // 4. Bridge deep barefoot inter-toe sandal cleft and wrap forefoot into a sleek fold-free closed shoe last when wearing shoes.
        // Shoe lasts are wrapped after posing by [wrapShoesLast]; here only the barefoot toes are smoothed.
        if (!wrapShoes) {
            for (i in 0 until n) {
                val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
                if (y !in 0.015f..0.028f || z < 0.135f) continue
                var maxY = y
                for (j in footRef) {
                    val jy = pos[j * 3 + 1]
                    if (jy in 0.018f..0.036f && (pos[j * 3] > 0f) == (x > 0f) && abs(pos[j * 3] - x) < 0.011f && abs(pos[j * 3 + 2] - z) < 0.010f) {
                        maxY = max(maxY, jy)
                    }
                }
                if (maxY > y) out[i * 3 + 1] = y + (maxY - y) * 0.45f
            }
        }
        // 5. Gently soften sharp nude inner-crotch/inguinal pinch for all clothed bodies (shorts, trousers, leggings, skirts).
        for (i in 0 until n) {
            val x = pos[i * 3]; val y = pos[i * 3 + 1]; val z = pos[i * 3 + 2]
            if (y !in yG0..yG1 || abs(x) >= 0.072f) continue
            var minZ = z; var maxZ = z
            for (j in groinRef) {
                if (abs(pos[j * 3 + 1] - y) < 0.020f) {
                    minZ = min(minZ, pos[j * 3 + 2]); maxZ = max(maxZ, pos[j * 3 + 2])
                }
            }
            val midZ = (minZ + maxZ) * 0.5f
            val k = if (wrapShoes) 1f else 0.78f
            if (z < 0f && z > minZ) out[i * 3 + 2] = z + (minZ + 0.008f - z) * 0.50f * k
            else if (z > 0f && z < maxZ) out[i * 3 + 2] = z + (maxZ - 0.005f - z) * 0.45f * k
            else out[i * 3 + 2] = z * (1f - 0.18f * k) + midZ * (0.18f * k)
        }
        System.arraycopy(out, 0, pos, 0, n * 3)
    }

    /**
     * Wraps each foot of a POSED body (feet straight along +Z, soles on y = 0) into a smooth closed shoe last:
     * one rounded toe cap and dome-shaped vamp instead of five toes and inter-toe crevices.
     */
    fun wrapShoesLast(posed: FloatArray) {
        val n = vertexCount
        val n0 = normals(posed)
        for (sgn in floatArrayOf(-1f, 1f)) {
            val foot = ArrayList<Int>(900)
            var heelZ = Float.MAX_VALUE; var toeTipZ = -Float.MAX_VALUE
            for (j in 0 until n) {
                val px = posed[j * 3]; val py = posed[j * 3 + 1]; val pz = posed[j * 3 + 2]
                if (py < 0.095f && (px >= 0f) == (sgn >= 0f)) {
                    foot.add(j); heelZ = min(heelZ, pz); toeTipZ = max(toeTipZ, pz)
                }
            }
            if (foot.size < 30 || toeTipZ - heelZ < 0.12f) continue
            val footLen = toeTipZ - heelZ
            val footMidZ = heelZ + 0.36f * footLen
            val toeBaseZ = heelZ + 0.54f * footLen
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            for (i in foot) if (posed[i * 3 + 2] > footMidZ) { minX = min(minX, posed[i * 3]); maxX = max(maxX, posed[i * 3]) }
            if (maxX - minX < 0.02f) continue
            val midX = (minX + maxX) * 0.5f; val halfW = (maxX - minX) * 0.5f
            fun uOf(x: Float) = ((x - midX) / halfW).coerceIn(-1f, 1f)
            fun capZ(u: Float) = toeTipZ - 0.018f * u * u
            fun vOf(z: Float, u: Float) = ((z - footMidZ) / max(0.03f, capZ(u) - footMidZ)).coerceIn(0f, 1f)
            fun domeY(u: Float, v: Float): Float {
                val arch = (1f - 0.56f * v * v).coerceAtLeast(0.28f)
                return (0.058f * arch * sqrt(max(0.10f, 1f - 0.72f * u * u))).coerceAtLeast(0.017f)
            }
            val upper = ArrayList<Int>(500); val sole = ArrayList<Int>(300)
            val soleStartZ = heelZ + 0.28f * footLen
            for (i in foot) {
                val x = posed[i * 3]; val y = posed[i * 3 + 1]; var z = posed[i * 3 + 2]
                val isPlantar = y <= 0.0045f || (z > soleStartZ && n0[i * 3 + 1] < -0.18f && y < 0.032f)
                if (isPlantar && z > soleStartZ) {
                    posed[i * 3 + 1] = (y * 0.08f).coerceIn(0f, 0.0025f)
                    if (z > footMidZ) sole.add(i)
                    continue
                }
                if (z <= footMidZ) continue
                val u = uOf(x)
                if (z > toeBaseZ + 0.012f) {
                    val wZ = ((z - toeBaseZ - 0.012f) / max(0.02f, toeTipZ - toeBaseZ - 0.012f)).coerceIn(0f, 1f) * 0.94f
                    z += (capZ(u) - z) * wZ
                    posed[i * 3 + 2] = z
                }
                val v = vOf(z, u)
                val dome = domeY(u, v)
                if (y < dome) posed[i * 3 + 1] = y + (dome - y) * 0.94f
                // Inter-toe wall vertices are eased slightly outward (never pinched inward).
                if (y < dome * 0.85f && v > 0.45f) {
                    val su = if (u >= 0f) 1f else -1f
                    val u2 = u + (su - u) * 0.12f
                    posed[i * 3] = x + (midX + u2 * halfW - x) * 0.5f
                }
                upper.add(i)
            }
            repeat(6) {
                val cur = posed.copyOf(n * 3)
                for ((layer, isUpper) in listOf(upper to true, sole to false)) {
                    for (i in layer) {
                        val x = cur[i * 3]; val z = cur[i * 3 + 2]
                        var sx = 0f; var sy = 0f; var sz = 0f; var cnt = 0
                        for (j in layer) {
                            val dx = cur[j * 3] - x; val dz = cur[j * 3 + 2] - z
                            if (dx * dx + dz * dz < 0.020f * 0.020f) {
                                sx += cur[j * 3]; sy += cur[j * 3 + 1]; sz += cur[j * 3 + 2]; cnt++
                            }
                        }
                        if (cnt < 3) continue
                        posed[i * 3 + 2] = z + (sz / cnt - z) * 0.6f
                        if (isUpper) {
                            posed[i * 3] = x + (sx / cnt - x) * 0.3f
                            posed[i * 3 + 1] = cur[i * 3 + 1] + (sy / cnt - cur[i * 3 + 1]) * 0.6f
                        } else {
                            posed[i * 3] = x + (sx / cnt - x) * 0.2f   // sole stays flat: y untouched
                        }
                    }
                }
            }
            for (i in upper) {
                if (posed[i * 3 + 2] <= footMidZ) continue
                val u = uOf(posed[i * 3])
                val minY = domeY(u, vOf(posed[i * 3 + 2], u)) * 0.95f
                if (posed[i * 3 + 1] < minY) posed[i * 3 + 1] = minY
            }
        }
    }
}

data class TorsoGirths(val chest: Float, val waist: Float, val hip: Float, val chestY: Float, val waistY: Float, val hipY: Float)

private val HALF_LUT = FloatArray(65536) { halfToFloat(it) }

/** Float16 bit pattern -> float. */
internal fun halfToFloat(h: Int): Float {
    val s = (h shr 15) and 1; val e = (h shr 10) and 0x1F; val f = h and 0x3FF
    val bits = when {
        e == 0 -> if (f == 0) s shl 31 else {   // subnormal
            var m = f; var ex = -1
            do { ex++; m = m shl 1 } while (m and 0x400 == 0)
            (s shl 31) or ((127 - 15 - ex) shl 23) or ((m and 0x3FF) shl 13)
        }
        e == 31 -> (s shl 31) or (0xFF shl 23) or (f shl 13)
        else -> (s shl 31) or ((e - 15 + 127) shl 23) or (f shl 13)
    }
    return java.lang.Float.intBitsToFloat(bits)
}

/** Skeleton + skin weights (top-4 bones per vertex). Bones are ordered parents-first. */
class Rig(
    val names: Array<String>, val parent: IntArray, val head: IntArray, val tail: IntArray,
    val skinIdx: ByteArray, val skinW: FloatArray,
) {
    val index: Map<String, Int> = names.withIndex().associate { it.value to it.index }
    val size get() = names.size
}
