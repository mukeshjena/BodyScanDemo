package com.p2m.bodyscan.human

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanHairTest {
    private val body: HumanBody by lazy {
        val dir = File("src/main/assets/human")
        HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
    }

    private fun head(rest: FloatArray): HumanHair.Head {
        val eL = HumanPoser.headOf(body, rest, "eye.L")!!; val eR = HumanPoser.headOf(body, rest, "eye.R")!!
        val hb = HumanPoser.headOf(body, rest, "head")!!
        var top = 0f
        for (i in 0 until body.vertexCount) top = maxOf(top, rest[i * 3 + 1])
        return HumanHair.Head((eL[1] + eR[1]) / 2f, (eL[2] + eR[2]) / 2f, (eL[0] + eR[0]) / 2f, ((eL[2] + eR[2]) / 2f + hb[2]) / 2f, top)
    }

    @Test fun shellCoversScalpOnlyAndIsBounded() {
        val full = body.evaluate(HumanParams(gender = 1f))
        val rest = full.copyOf(body.vertexCount * 3)
        val nrm = body.normals(rest)
        val h = head(full)
        val shell = HumanHair.build(rest, nrm, body.uvs, body.indices, h, HairVolume.DEFAULT)
        assertNotNull(shell)
        val s = shell!!
        println("hair shell: verts=${s.vertexCount} tris=${s.indices.size / 3}")
        assertTrue("verts ${s.vertexCount}", s.vertexCount in 300..6000)
        // every shell vertex is on the head: above the nape line, and within 5 cm of some body vertex
        var minY = 1e9f
        for (i in 0 until s.vertexCount) minY = minOf(minY, s.positions[i * 3 + 1])
        assertTrue("shell reaches too low: $minY vs eye ${h.eyeY}", minY > h.eyeY - 0.14f)
        for (i in 0 until s.vertexCount step 37) {
            var best = 1e9f
            for (j in 0 until body.vertexCount) {
                val dx = s.positions[i * 3] - rest[j * 3]; val dy = s.positions[i * 3 + 1] - rest[j * 3 + 1]; val dz = s.positions[i * 3 + 2] - rest[j * 3 + 2]
                best = minOf(best, dx * dx + dy * dy + dz * dz)
            }
            assertTrue("shell vertex $i is ${Math.sqrt(best.toDouble())} m from the body", best < 0.052f * 0.052f)
        }
        assertEquals(s.vertexCount * 2, s.uvs!!.size)
    }

    @Test fun noPhotosGivesDefaultVolumeAndBoundedEstimate() {
        val rest = body.evaluate(HumanParams(gender = 1f))
        val h = head(rest)
        assertEquals(HairVolume.DEFAULT.top, HumanHair.estimate(null, h, rest, body.vertexCount).top, 1e-6f)
        // a synthetic front photo with a big head silhouette: estimate stays inside the clamps
        val w = 300; val hh = 800
        val mask = ByteArray(w * hh)
        for (y in 100 until 800) for (x in 110..190) mask[y * w + x] = 1          // person column starting at row 100
        for (y in 60 until 100) for (x in 120..180) mask[y * w + x] = 1           // tall hair above it
        val lx = FloatArray(33) { 150f }; val ly = FloatArray(33) { 400f }
        ly[2] = 150f; ly[5] = 150f; ly[0] = 160f
        val front = PhotoView(ViewKind.FRONT, w, hh, IntArray(w * hh), mask, lx, ly, 60, 799)
        val vol = HumanHair.estimate(PhotoViews(front, null, null), h, rest, body.vertexCount)
        println("estimated $vol: top=${vol.top} side=${vol.side} back=${vol.back}")
        assertTrue(vol.top in 0.004f..0.05f && vol.side in 0.004f..0.04f && vol.back in 0.004f..0.04f)
    }
}

class HumanHairPreview {
    @Test fun renderHeadWithAndWithoutHair() {
        val dir = File("src/main/assets/human")
        val body = HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
        val full = body.evaluate(HumanParams(gender = 1f))
        val rest = full.copyOf(body.vertexCount * 3)
        val nrm = body.normals(rest)
        val eL = HumanPoser.headOf(body, full, "eye.L")!!; val eR = HumanPoser.headOf(body, full, "eye.R")!!; val hb = HumanPoser.headOf(body, full, "head")!!
        var top = 0f
        for (i in 0 until body.vertexCount) top = maxOf(top, rest[i * 3 + 1])
        val head = HumanHair.Head((eL[1] + eR[1]) / 2f, (eL[2] + eR[2]) / 2f, (eL[0] + eR[0]) / 2f, ((eL[2] + eR[2]) / 2f + hb[2]) / 2f, top)
        val vol = HairVolume(0.03f, 0.02f, 0.025f, 0.004f)
        val shell = HumanHair.build(rest, nrm, body.uvs, body.indices, head, vol)!!
        val out = File(System.getProperty("preview.dir") ?: "build/preview"); out.mkdirs()
        val crop = floatArrayOf(0.86f, 1.0f)
        for (yaw in listOf(0f, 70f, 180f)) {
            // body in skin colour, hair shell in dark brown: merge into one mesh with per-vertex colours via UV hack (tex = 2 pixels)
            val pos = rest + shell.positions; val nn = nrm + shell.normals
            val idx = body.indices + IntArray(shell.indices.size) { shell.indices[it] + body.vertexCount }
            val uvs = FloatArray(pos.size / 3 * 2) { if (it / 2 < body.vertexCount) 0.25f else 0.75f }
            val tex = intArrayOf(0xD9A98A, 0x2B1E16, 0, 0)
            val im = MeshPreview.render(pos, nn, idx, 520, 520, yaw, uvs, tex, 2, 1, crop)
            MeshPreview.writePng(File(out, "hair_yaw${yaw.toInt()}.png"), im.w, im.h, im.px)
        }
        println("HAIRPREVIEW " + out.absolutePath)
    }
}
