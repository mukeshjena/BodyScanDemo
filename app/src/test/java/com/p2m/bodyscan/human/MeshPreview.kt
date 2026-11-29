package com.p2m.bodyscan.human

import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.cos
import kotlin.math.sin

/** JVM-only software renderer used by tests to eyeball meshes / textures (orthographic, z-buffered, Lambert). */
object MeshPreview {
    fun render(
        pos: FloatArray, nrm: FloatArray, idx: IntArray, w: Int, h: Int, yawDeg: Float,
        uv: FloatArray? = null, tex: IntArray? = null, texW: Int = 0, texH: Int = 0, crop: FloatArray? = null,
    ): Image {
        val img = Image(w, h)
        val z = FloatArray(w * h) { -1e9f }
        val n = pos.size / 3
        val a = Math.toRadians(yawDeg.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        val rx = FloatArray(n); val ry = FloatArray(n); val rz = FloatArray(n)
        var minY = 1e9f; var maxY = -1e9f
        for (i in 0 until n) {
            val x = pos[i * 3]; val y = pos[i * 3 + 1]; val zz = pos[i * 3 + 2]
            rx[i] = x * c + zz * s; ry[i] = y; rz[i] = -x * s + zz * c
            minY = minOf(minY, ry[i]); maxY = maxOf(maxY, ry[i])
        }
        // crop = [yBottomFrac, yTopFrac] of the body to show (e.g. head close-up)
        val y0 = if (crop != null) minY + (maxY - minY) * crop[0] else minY
        val y1 = if (crop != null) minY + (maxY - minY) * crop[1] else maxY
        val scale = h * 0.94f / (y1 - y0)
        fun sx(i: Int) = w / 2f + rx[i] * scale
        fun sy(i: Int) = h * 0.97f - (ry[i] - y0) * scale
        var t = 0
        while (t < idx.size) {
            val ia = idx[t]; val ib = idx[t + 1]; val ic = idx[t + 2]; t += 3
            val x0 = sx(ia); val y0s = sy(ia); val x1 = sx(ib); val y1s = sy(ib); val x2 = sx(ic); val y2s = sy(ic)
            val den = (y1s - y2s) * (x0 - x2) + (x2 - x1) * (y0s - y2s)
            if (den > -1e-6f && den < 1e-6f) continue
            val minX = maxOf(0, minOf(x0, x1, x2).toInt()); val maxX = minOf(w - 1, maxOf(x0, x1, x2).toInt() + 1)
            val minYp = maxOf(0, minOf(y0s, y1s, y2s).toInt()); val maxYp = minOf(h - 1, maxOf(y0s, y1s, y2s).toInt() + 1)
            for (py in minYp..maxYp) for (px in minX..maxX) {
                val fx = px + 0.5f; val fy = py + 0.5f
                val l0 = ((y1s - y2s) * (fx - x2) + (x2 - x1) * (fy - y2s)) / den
                val l1 = ((y2s - y0s) * (fx - x2) + (x0 - x2) * (fy - y2s)) / den
                val l2 = 1f - l0 - l1
                if (l0 < 0 || l1 < 0 || l2 < 0) continue
                val zz = l0 * rz[ia] + l1 * rz[ib] + l2 * rz[ic]
                if (zz <= z[py * w + px]) continue
                z[py * w + px] = zz
                fun nrmC(k: Int) = l0 * nrm[ia * 3 + k] + l1 * nrm[ib * 3 + k] + l2 * nrm[ic * 3 + k]
                val nx = nrmC(0); val ny = nrmC(1); val nz = nrmC(2)
                val vz = -nx * s + nz * c                       // view-space normal z
                val vx = nx * c + nz * s
                val nl = Math.sqrt((vx * vx + ny * ny + vz * vz).toDouble()).toFloat().coerceAtLeast(1e-6f)
                val bx = vx / nl; val by = ny / nl; val bz = vz / nl
                // Studio lighting: soft key (upper right front) + fill (left) + rim (behind, grazing) over an ambient floor.
                val key = (0.40f * bx + 0.45f * by + 0.80f * bz).coerceAtLeast(0f)
                val fill = (-0.70f * bx + 0.10f * by + 0.70f * bz).coerceAtLeast(0f)
                val rim = (0.30f * bx + 0.35f * by - 0.88f * bz).coerceAtLeast(0f)
                val lambert = (0.30f + 0.62f * key + 0.20f * fill + 0.14f * rim).coerceIn(0f, 1.1f)
                var r = 215; var g = 180; var b = 160
                if (uv != null && tex != null) {
                    val u = l0 * uv[ia * 2] + l1 * uv[ib * 2] + l2 * uv[ic * 2]
                    val v = l0 * uv[ia * 2 + 1] + l1 * uv[ib * 2 + 1] + l2 * uv[ic * 2 + 1]
                    // Bilinear texel interpolation (texel centres at +0.5) instead of nearest-neighbour.
                    val fu = (u * texW - 0.5f).coerceIn(0f, texW - 1f); val fv = (v * texH - 0.5f).coerceIn(0f, texH - 1f)
                    val tx0 = fu.toInt(); val ty0 = fv.toInt()
                    val tx1 = minOf(tx0 + 1, texW - 1); val ty1 = minOf(ty0 + 1, texH - 1)
                    val ax = fu - tx0; val ay = fv - ty0
                    val p00 = tex[ty0 * texW + tx0]; val p10 = tex[ty0 * texW + tx1]
                    val p01 = tex[ty1 * texW + tx0]; val p11 = tex[ty1 * texW + tx1]
                    fun ch(sh: Int): Int {
                        val top = ((p00 shr sh) and 0xFF) * (1f - ax) + ((p10 shr sh) and 0xFF) * ax
                        val bot = ((p01 shr sh) and 0xFF) * (1f - ax) + ((p11 shr sh) and 0xFF) * ax
                        return (top * (1f - ay) + bot * ay + 0.5f).toInt().coerceIn(0, 255)
                    }
                    r = ch(16); g = ch(8); b = ch(0)
                }
                img.set(px, py, ((r * lambert).toInt().coerceIn(0, 255) shl 16) or ((g * lambert).toInt().coerceIn(0, 255) shl 8) or (b * lambert).toInt().coerceIn(0, 255))
            }
        }
        return img
    }

    class Image(val w: Int, val h: Int) {
        val px = IntArray(w * h) { 0x101820 }
        fun set(x: Int, y: Int, rgb: Int) { px[y * w + x] = rgb }
    }

    /** Writes [argb] (w*h, opaque) as an 8-bit RGB PNG. */
    fun writePng(file: File, w: Int, h: Int, argb: IntArray) {
        val raw = ByteArray((w * 3 + 1) * h)
        var o = 0
        for (y in 0 until h) { raw[o++] = 0; for (x in 0 until w) { val p = argb[y * w + x]; raw[o++] = (p shr 16).toByte(); raw[o++] = (p shr 8).toByte(); raw[o++] = p.toByte() } }
        val d = Deflater(6); d.setInput(raw); d.finish()
        val buf = java.io.ByteArrayOutputStream(); val tmp = ByteArray(65536)
        while (!d.finished()) buf.write(tmp, 0, d.deflate(tmp))
        fun chunk(out: java.io.OutputStream, type: String, data: ByteArray) {
            val dos = java.io.DataOutputStream(out); dos.writeInt(data.size)
            val td = type.toByteArray() + data; dos.write(td)
            val crc = CRC32(); crc.update(td); dos.writeInt(crc.value.toInt())
        }
        file.outputStream().use { out ->
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
            val hdr = java.io.ByteArrayOutputStream(); val dh = java.io.DataOutputStream(hdr)
            dh.writeInt(w); dh.writeInt(h); dh.write(byteArrayOf(8, 2, 0, 0, 0))
            chunk(out, "IHDR", hdr.toByteArray()); chunk(out, "IDAT", buf.toByteArray()); chunk(out, "IEND", ByteArray(0))
        }
    }
}
