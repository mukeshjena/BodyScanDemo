package com.p2m.bodyscan.human

import com.p2m.bodyscan.avatar.BodyTextureFactory
import com.p2m.bodyscan.avatar.FaceAsset
import com.p2m.bodyscan.avatar.FaceSkin
import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanCapture
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.face.CanonicalFace
import com.p2m.bodyscan.face.FaceAssetFactory
import com.p2m.bodyscan.face.FaceLandmarks
import com.p2m.bodyscan.measure.MeasurementEngine
import com.p2m.bodyscan.vision.CategoryBuilder
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.Landmark
import com.p2m.bodyscan.vision.PersonMask
import com.p2m.bodyscan.vision.PoseFrame
import com.p2m.bodyscan.vision.WorldLandmark
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Developer harness (skipped unless BAKE_DUMPS is set): runs the real measurement -> fit -> pose -> texture-bake
 * pipeline on pose dumps of real photos (written by a desktop MediaPipe script, one `<view>.bin` per photo) and renders a
 * turntable so body/texture quality can be checked without a device.
 *
 * BAKE_DUMPS = "setDir|heightCm|weightKg;setDir|..." ; each setDir holds front.bin, back.bin, sideA.bin.
 * Output: BAKE_OUT (default build/bake) / <set>_turntable.png and <set>_tex.png.
 */
class RealPhotoBakeHarness {

    private fun load(f: File): VisionFrame {
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val w = bb.int; val h = bb.int
        val argb = IntArray(w * h) { bb.int }
        val prob = FloatArray(w * h) { bb.float }
        val img = List(33) { Landmark(bb.float, bb.float, bb.float, bb.float) }
        val wld = List(33) { WorldLandmark(bb.float, bb.float, bb.float, bb.float) }
        val pose = PoseFrame(0L, img, wld, w, h)
        val person = CategoryBuilder.threshold(prob)
        return VisionFrame(pose, PersonMask(w, h, person), CategoryFrame(w, h, CategoryBuilder.build(person, w, h, pose), argb))
    }

    private fun loadFace(f: File, canonical: CanonicalFace): FaceAsset? {
        if (!f.exists()) return null
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val w = bb.int; val h = bb.int; val nLm = bb.int
        val argb = IntArray(w * h) { bb.int }
        val xyz = FloatArray(nLm * 3) { bb.float }
        return runCatching { FaceAssetFactory.fromPixels(argb, w, h, FaceLandmarks(xyz), canonical) }.getOrNull()
    }

    @Test fun bakeRealPhotos() {
        val spec = System.getenv("BAKE_DUMPS")
        assumeTrue(!spec.isNullOrBlank())
        val out = File(System.getenv("BAKE_OUT") ?: "build/bake").apply { mkdirs() }
        val dir = File("src/main/assets/human")
        val canonical = File("src/main/assets/face/canonical_face.bin").inputStream().use { CanonicalFace.parse(it) }
        HumanProvider.install(HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream())))
        for (item in spec!!.split(';').filter { it.isNotBlank() }) {
            val parts = item.split('|')
            val path = parts[0]; val hS = parts[1]; val wS = parts[2]
            val gender = parts.getOrNull(3)?.toFloatOrNull() ?: 1f
            val set = File(path)
            val heightCm = hS.toFloat(); val weightKg = wS.toFloat()
            fun five(v: VisionFrame) = List(5) { CapturedFrame(v, 1f) }
            val front = load(File(set, "front.bin"))
            val steps = mutableMapOf(ScanStepType.FRONT to five(front), ScanStepType.FRONT_FINISH to five(front))
            File(set, "back.bin").takeIf { it.exists() }?.let { steps[ScanStepType.BACK] = five(load(it)) }
            File(set, "sideA.bin").takeIf { it.exists() }?.let { steps[ScanStepType.SIDE] = five(load(it)) }
            val face = loadFace(File(set, "face.bin"), canonical)
            val r = MeasurementEngine().compute(ScanCapture(heightCm, weightKg, steps)).getOrThrow()
            val m = r.measurements
            println("BAKE ${set.name} gender=$gender face=${face != null} H=${m.heightCm} sh=${m.shoulderWidth} chest=${m.chest} waist=${m.waist} hip=${m.hip} thigh=${m.thigh} inseam=${m.inseam} shoe=0x${Integer.toHexString(r.colors.shoes ?: 0)}")
            val skin = face?.let { FaceSkin.estimate(it) } ?: r.colors.skin
            val tex = BodyTextureFactory.build(steps, heightCm, skin, face, r.colors)
            val v = tex?.views
            println("BAKE views front=${v?.front != null} back=${v?.back != null} side=${v?.side != null} nearLeft=${v?.side?.nearLeft} zSign=${v?.side?.zSign}")
            HumanTextureBaker.debugPrint = true
            HumanTextureBaker.debugOnly = System.getenv("BAKE_ONLY")?.let { ViewKind.valueOf(it) }
            val t0 = System.currentTimeMillis()
            val human = HumanAvatar.fit(m, gender, tex, face, skin, r.colors.shoes ?: 0, r.torso) ?: error("fit failed")
            println("BAKE fit+bake ${System.currentTimeMillis() - t0} ms report=${human.report}")
            val mesh = human.mesh
            val hair = human.hairMesh
            val posAll = if (hair != null) mesh.positions + hair.positions else mesh.positions
            val nrmAll = if (hair != null) mesh.normals + hair.normals else mesh.normals
            val nv = mesh.positions.size / 3
            val idxAll = if (hair != null) mesh.indices + IntArray(hair.indices.size) { hair.indices[it] + nv } else mesh.indices
            val size = human.textureSize
            val texPx = human.textureArgb!!
            // MeshPreview samples row = v * h; the baked atlas has row 0 at v = 1
            val uvRaw = if (hair != null && hair.uvs != null) mesh.uvs!! + hair.uvs!! else mesh.uvs!!
            val uvF = FloatArray(uvRaw.size) { if (it % 2 == 1) 1f - uvRaw[it] else uvRaw[it] }
            val yaws = floatArrayOf(0f, 45f, 90f, 135f, 180f, 225f, 270f, 315f)
            val cw = 300; val ch = 620
            val grid = IntArray(cw * 4 * ch * 2)
            for ((k, yaw) in yaws.withIndex()) {
                val img = MeshPreview.render(posAll, nrmAll, idxAll, cw, ch, yaw, uvF, texPx, size, size)
                val ox = (k % 4) * cw; val oy = (k / 4) * ch
                for (y in 0 until ch) for (x in 0 until cw) grid[(oy + y) * cw * 4 + ox + x] = img.px[y * cw + x]
            }
            MeshPreview.writePng(File(out, "${set.name}_turntable.png"), cw * 4, ch * 2, grid)
            // High-resolution head + upper torso close-up grid for fine inspection (hairline, face, neck, shoulders).
            val headCrop = floatArrayOf(0.70f, 1.01f)
            val hcYaws = floatArrayOf(0f, 35f, 90f, 180f, 270f, 325f)
            val hw = 360; val hh = 420
            val headGrid = IntArray(hw * 3 * hh * 2)
            for ((k, yaw) in hcYaws.withIndex()) {
                val img = MeshPreview.render(posAll, nrmAll, idxAll, hw, hh, yaw, uvF, texPx, size, size, headCrop)
                val ox = (k % 3) * hw; val oy = (k / 3) * hh
                for (y in 0 until hh) for (x in 0 until hw) headGrid[(oy + y) * hw * 3 + ox + x] = img.px[y * hw + x]
            }
            MeshPreview.writePng(File(out, "${set.name}_head.png"), hw * 3, hh * 2, headGrid)
            HumanTextureBaker.debugSource?.let { src ->
                for ((k, yaw) in yaws.withIndex()) {
                    val img = MeshPreview.render(posAll, nrmAll, idxAll, cw, ch, yaw, uvF, src, size, size)
                    val ox = (k % 4) * cw; val oy = (k / 4) * ch
                    for (y in 0 until ch) for (x in 0 until cw) grid[(oy + y) * cw * 4 + ox + x] = img.px[y * cw + x]
                }
                MeshPreview.writePng(File(out, "${set.name}_source.png"), cw * 4, ch * 2, grid)
            }
            MeshPreview.writePng(File(out, "${set.name}_tex.png"), size, size, texPx)
        }
    }
}
