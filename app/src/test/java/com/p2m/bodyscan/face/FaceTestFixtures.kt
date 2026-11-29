package com.p2m.bodyscan.face

import java.io.File
import kotlin.math.cos
import kotlin.math.sin

object FaceTestFixtures {
    val canonical: CanonicalFace by lazy {
        val f = listOf("src/main/assets/face/canonical_face.bin", "app/src/main/assets/face/canonical_face.bin")
            .map { File(it) }.first { it.exists() }
        f.inputStream().use { CanonicalFace.parse(it) }
    }

    /**
     * Landmarks of the canonical model, rotated by yaw/pitch/roll (degrees), scaled so the face is [widthFrac] of the
     * image width, placed at the centre of a [w] x [h] image. Conventions: image y down, z toward camera negative.
     */
    fun landmarks(w: Int, h: Int, widthFrac: Float, yawDeg: Float = 0f, pitchDeg: Float = 0f, rollDeg: Float = 0f): FaceLandmarks {
        val c = canonical
        val n = c.vertexCount
        val yaw = Math.toRadians(yawDeg.toDouble()); val pitch = Math.toRadians(pitchDeg.toDouble()); val roll = Math.toRadians(rollDeg.toDouble())
        val scale = widthFrac * w / 15.33f // canonical edge-to-edge width is 15.33 units
        val out = FloatArray(468 * 3)
        for (i in 0 until n) {
            var x = c.xyz[3 * i].toDouble(); var y = c.xyz[3 * i + 1].toDouble(); var z = c.xyz[3 * i + 2].toDouble()
            // yaw about y
            var x1 = x * cos(yaw) + z * sin(yaw); var z1 = -x * sin(yaw) + z * cos(yaw); x = x1; z = z1
            // pitch about x
            val y1 = y * cos(pitch) - z * sin(pitch); z1 = y * sin(pitch) + z * cos(pitch); y = y1; z = z1
            // roll about z
            x1 = x * cos(roll) - y * sin(roll); val y2 = x * sin(roll) + y * cos(roll); x = x1; y = y2
            out[3 * i] = (0.5 + x * scale / w).toFloat()
            out[3 * i + 1] = (0.5 - y * scale / h).toFloat()
            out[3 * i + 2] = (-z * scale / w).toFloat()
        }
        return FaceLandmarks(out)
    }

    fun analysis(w: Int, h: Int, lm: FaceLandmarks?, count: Int = 1, shapes: Map<String, Float> = emptyMap()) =
        FaceAnalysis(count, lm, shapes, w, h)
}
