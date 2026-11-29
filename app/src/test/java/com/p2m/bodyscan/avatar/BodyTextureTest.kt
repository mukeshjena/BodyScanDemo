package com.p2m.bodyscan.avatar

import com.p2m.bodyscan.core.CapturedFrame
import com.p2m.bodyscan.core.ScanStepType
import com.p2m.bodyscan.core.VisionFrame
import com.p2m.bodyscan.vision.CategoryFrame
import com.p2m.bodyscan.vision.TestPoses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BodyTextureTest {
    private val w = 200
    private val h = 400

    /** A flat grey person rectangle on black with a red band at chest height. */
    private fun frame(): CapturedFrame {
        val pose = TestPoses.standing(cx = 0.5f, top = 0.1f, bottom = 0.9f)
        val cat = ByteArray(w * h)
        val px = IntArray(w * h) { 0xFF000000.toInt() }
        for (y in 40 until 360) for (x in 70 until 130) {
            cat[y * w + x] = 4
            px[y * w + x] = if (y in 110..130) 0xFFCC2222.toInt() else 0xFF808080.toInt()
        }
        return CapturedFrame(VisionFrame(pose, null, CategoryFrame(w, h, cat, px)), 1f)
    }

    private val frames = mapOf(
        ScanStepType.FRONT to listOf(frame()),
        ScanStepType.BACK to listOf(frame()),
    )

    @Test fun buildsAtlasWithBothViews() {
        val t = BodyTextureFactory.build(frames, 170f, 0xFFD0A080.toInt())
        assertNotNull(t)
        assertNotNull(t!!.back)
        assertEquals(BodyTextureFactory.ATLAS_W * BodyTextureFactory.ATLAS_H, t.argb.size)
        assertEquals(-1, t.argb.indexOfFirst { (it ushr 24) != 0xFF }) // fully opaque, background bled away
    }

    @Test fun noPersonGivesNoTexture() {
        assertEquals(null, BodyTextureFactory.build(emptyMap(), 170f, 0))
    }

    @Test fun projectionGivesUvsInsideAtlasForEveryPart() {
        val t = BodyTextureFactory.build(frames, 170f, 0xFFD0A080.toInt())!!
        val layout = AvatarGeometry.layout(AvatarParams())
        val parts = BodyProjection.apply(layout, AvatarGeometry.parts(layout), t, hasFace = false)
        assertTrue(parts.isNotEmpty())
        for (p in parts) {
            val uv = p.mesh.uvs!!
            assertEquals(p.mesh.positions.size / 3 * 2, uv.size)
            assertTrue(p.id, uv.all { it in 0f..1f })
            assertEquals(PartMaterial.PHOTO, p.material)
        }
    }
}
