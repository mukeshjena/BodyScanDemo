package com.p2m.bodyscan.measure

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.Lm
import com.p2m.bodyscan.vision.PoseFrame

/**
 * Extracts skin / hair / top / bottom colours from category frames (1 hair, 2 body-skin, 3 face-skin, 4 clothes).
 * Lab-space median after trimming highlights and shadows (middle ~60 % lightness); patterned clothes fall back to
 * the dominant colour. Pure Kotlin.
 */
object ColorSampler {
    internal const val MIN_PIXELS = 120
    internal const val TRIM_LOW = 0.20
    internal const val TRIM_HIGH = 0.80

    /** Mean Lab distance to the median above which a garment counts as patterned. */
    internal const val PATTERN_SPREAD = 22.0
    private const val FRAMES_PER_STEP = 3
    private const val MAX_PIXELS_PER_CLASS = 60_000

    fun sample(frames: Map<ScanStepType, List<CapturedFrame>>): ColorPalette {
        val skin = IntBuf()
        val hair = IntBuf()
        val top = IntBuf()
        val bottom = IntBuf()
        val shoes = IntBuf()
        val strip = IntBuf()
        val forearm = IntBuf()
        for (step in listOf(ScanStepType.FRONT, ScanStepType.FRONT_FINISH, ScanStepType.BACK)) {
            val best = (frames[step] ?: emptyList())
                .filter { it.frame.category != null }
                .sortedByDescending { it.quality }
                .take(FRAMES_PER_STEP)
            for (cf in best) {
                val cat = cf.frame.category ?: continue
                val pose = cf.frame.pose
                val hipLine = if (pose.hasPerson)
                    (pose.image[Lm.L_HIP].y + pose.image[Lm.R_HIP].y) / 2f * cat.height
                else 0.55f * cat.height
                val shoeLine = if (pose.hasPerson)
                    maxOf(pose.image[Lm.L_ANKLE].y, pose.image[Lm.R_ANKLE].y) * cat.height - 0.02f * cat.height
                else 2f * cat.height
                collect(cat, hipLine, shoeLine, skin, hair, top, bottom, shoes)
                if (step == ScanStepType.FRONT || step == ScanStepType.FRONT_FINISH) collectInner(cat, pose, strip, forearm)
            }
        }
        val d = ColorPalette.DEFAULT
        val skinC = representative(skin.toArray(), allowDominant = false) ?: d.skin
        val topC = representative(top.toArray(), allowDominant = true) ?: d.top
        val inner = innerGarments(strip.toArray(), topC)
        val sleeves = forearm.size >= 30 && forearm.toArray().let { px ->
            val m = meanColor(px)
            ColorMath.deltaE(m, topC) < ColorMath.deltaE(m, skinC)
        }
        val rawShoes = representative(shoes.toArray(), allowDominant = false)
        // Barefoot feet below ankleY are skin-toned (even when darkened by floor shadows): keep skin-hue feet as barefoot.
        val skinLab = ColorMath.argbToLab(skinC)
        val skinSat = kotlin.math.hypot(skinLab[1], skinLab[2])
        val shoesC = rawShoes?.takeIf { s ->
            val dE = ColorMath.deltaE(s, skinC)
            if (dE <= 14.0) return@takeIf false
            val sLab = ColorMath.argbToLab(s)
            val sSat = kotlin.math.hypot(sLab[1], sLab[2])
            // Neutral white/gray/black footwear is never barefoot skin, even if Lab distance to fair skin is small.
            val neutral = sSat < maxOf(7.0, skinSat * 0.38) || sLab[1] < maxOf(2.0, skinLab[1] * 0.30)
            if (neutral) return@takeIf true
            // Brown/tan leather is much darker than skin (dE > 22 or L < 0.65 * skin L) and counts as footwear; only a
            // mildly shaded, same-hue patch is treated as barefoot skin.
            val shadowedSkin = dE < 22.0 && sLab[0] >= skinLab[0] * 0.55 &&
                kotlin.math.abs(sLab[1] - skinLab[1]) < 6.0 && sLab[2] >= skinLab[2] * 0.50
            !shadowedSkin
        }
        return ColorPalette(
            skin = skinC,
            hair = representative(hair.toArray(), allowDominant = false) ?: d.hair,
            top = topC,
            bottom = representative(bottom.toArray(), allowDominant = true) ?: d.bottom,
            shoes = shoesC,
            shirt = inner.first, tie = inner.second, longSleeves = sleeves,
        )
    }

    /** Pixels down the middle of the chest (shirt/tie under an open jacket) and on the forearms (sleeve vs skin). */
    private fun collectInner(c: CategoryFrame, pose: PoseFrame, strip: IntBuf, forearm: IntBuf) {
        if (!pose.hasPerson) return
        val w = c.width.toFloat(); val h = c.height.toFloat()
        val l = pose.image
        val shY = (l[Lm.L_SHOULDER].y + l[Lm.R_SHOULDER].y) / 2f * h
        val hipY = (l[Lm.L_HIP].y + l[Lm.R_HIP].y) / 2f * h
        val cx = (l[Lm.L_SHOULDER].x + l[Lm.R_SHOULDER].x) / 2f * w
        val span = kotlin.math.abs(l[Lm.L_SHOULDER].x - l[Lm.R_SHOULDER].x) * w
        val y0 = (shY + 0.10f * (hipY - shY)).toInt(); val y1 = (shY + 0.78f * (hipY - shY)).toInt()
        val x0 = (cx - 0.22f * span).toInt(); val x1 = (cx + 0.22f * span).toInt()
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(c.height)) for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(c.width)) {
            if (c.category[y * c.width + x].toInt() == 4) strip.add(c.argb[y * c.width + x])
        }
        for ((e, wr) in listOf(Lm.L_ELBOW to Lm.L_WRIST, Lm.R_ELBOW to Lm.R_WRIST)) {
            val mx = (l[e].x * 0.55f + l[wr].x * 0.45f) * w; val my = (l[e].y * 0.55f + l[wr].y * 0.45f) * h
            val r = 0.012f * h
            for (y in (my - r).toInt()..(my + r).toInt()) for (x in (mx - r).toInt()..(mx + r).toInt()) {
                if (x in 0 until c.width && y in 0 until c.height && c.category[y * c.width + x].toInt() != 0) forearm.add(c.argb[y * c.width + x])
            }
        }
    }

    /** (shirt, tie): a clearly lighter group in the chest strip is the shirt; a third distinct group is the tie. */
    private fun innerGarments(px: IntArray, top: Int): Pair<Int?, Int?> {
        if (px.size < 200) return null to null
        val topLab = ColorMath.argbToLab(top)
        val labs = px.map { ColorMath.argbToLab(it) }
        val light = px.indices.filter { labs[it][0] > topLab[0] + 22.0 }
        if (light.size < 0.05 * px.size) return null to null
        val brightest = light.sortedByDescending { labs[it][0] }.take(maxOf(30, light.size / 2))
        val shirt = representative(IntArray(brightest.size) { px[brightest[it]] }, allowDominant = false) ?: return null to null
        val shirtLab = ColorMath.argbToLab(shirt)
        val other = px.indices.filter { ColorMath.deltaE(labs[it], topLab) > 16.0 && ColorMath.deltaE(labs[it], shirtLab) > 28.0 }
        val vivid = other.sortedByDescending { kotlin.math.hypot(labs[it][1], labs[it][2]) }.take(maxOf(30, other.size / 2))
        val tie = if (other.size >= 0.08 * px.size) representative(IntArray(vivid.size) { px[vivid[it]] }, allowDominant = false) else null
        return shirt to tie
    }

    private fun meanColor(px: IntArray): Int {
        var r = 0L; var g = 0L; var b = 0L
        for (p in px) { r += (p shr 16) and 0xFF; g += (p shr 8) and 0xFF; b += p and 0xFF }
        val n = px.size
        return (0xFF shl 24) or ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
    }

    private fun collect(c: CategoryFrame, hipLine: Float, shoeLine: Float, skin: IntBuf, hair: IntBuf, top: IntBuf, bottom: IntBuf, shoes: IntBuf) {
        val w = c.width
        val h = c.height
        val step = if (w * h > 100_000) 2 else 1
        var y = 1
        while (y < h - 1) {
            var x = 1
            while (x < w - 1) {
                val i = y * w + x
                val cat = c.category[i]
                // skip background/others and blended edge pixels (all 4 neighbours must share the class)
                if (cat.toInt() == 5 && y > shoeLine &&
                    c.category[i - 1] == cat && c.category[i + 1] == cat && c.category[i - w] == cat && c.category[i + w] == cat
                ) shoes.add(c.argb[i])
                if (cat.toInt() != 0 && cat.toInt() != 5 &&
                    c.category[i - 1] == cat && c.category[i + 1] == cat &&
                    c.category[i - w] == cat && c.category[i + w] == cat
                ) {
                    val px = c.argb[i]
                    when (cat.toInt()) {
                        1 -> hair.add(px)
                        2, 3 -> skin.add(px)
                        4 -> if (y < hipLine) top.add(px) else bottom.add(px)
                    }
                }
                x += step
            }
            y += step
        }
        for (b in listOf(skin, hair, top, bottom, shoes)) b.capTo(MAX_PIXELS_PER_CLASS)
    }

    /**
     * Representative colour of [pixels]: trims to the middle lightness band, then Lab median; for patterned
     * samples (when [allowDominant]) the dominant quantised colour instead. Null if too few pixels.
     */
    internal fun representative(pixels: IntArray, allowDominant: Boolean): Int? {
        val n = pixels.size
        if (n < MIN_PIXELS) return null
        val lab = Array(n) { DoubleArray(3) }
        for (i in 0 until n) ColorMath.argbToLab(pixels[i], lab[i])
        val order = (0 until n).sortedBy { lab[it][0] }
        val from = (n * TRIM_LOW).toInt()
        val to = (n * TRIM_HIGH).toInt().coerceAtLeast(from + 1)
        val kept = order.subList(from, to)
        val med = DoubleArray(3) { ch -> kept.map { lab[it][ch] }.sorted().let { it[it.size / 2] } }
        if (allowDominant) {
            val spread = kept.sumOf { ColorMath.deltaE(lab[it], med) } / kept.size
            if (spread > PATTERN_SPREAD) return dominant(kept.map { pixels[it] })
        }
        return ColorMath.labToArgb(med[0], med[1], med[2])
    }

    /** Mode of a 4-bit-per-channel histogram, averaged over the pixels in the winning bin. */
    internal fun dominant(pixels: List<Int>): Int {
        val counts = HashMap<Int, Int>()
        for (p in pixels) counts.merge(key(p), 1, Int::plus)
        val bestKey = counts.maxByOrNull { it.value }!!.key
        var r = 0L
        var g = 0L
        var b = 0L
        var c = 0
        for (p in pixels) if (key(p) == bestKey) {
            r += (p shr 16) and 0xFF
            g += (p shr 8) and 0xFF
            b += p and 0xFF
            c++
        }
        return (0xFF shl 24) or ((r / c).toInt() shl 16) or ((g / c).toInt() shl 8) or (b / c).toInt()
    }

    private fun key(p: Int) = (((p shr 20) and 0xF) shl 8) or (((p shr 12) and 0xF) shl 4) or ((p shr 4) and 0xF)

    private class IntBuf {
        var data = IntArray(1024)
        var size = 0
        fun add(v: Int) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
        fun capTo(max: Int) {
            if (size <= max) return
            val stride = size / max + 1
            var j = 0
            var i = 0
            while (i < size) { data[j++] = data[i]; i += stride }
            size = j
        }
        fun toArray(): IntArray = data.copyOf(size)
    }
}
