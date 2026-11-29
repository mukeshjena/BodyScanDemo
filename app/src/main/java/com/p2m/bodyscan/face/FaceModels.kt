package com.p2m.bodyscan.face

import java.io.DataInputStream
import java.io.InputStream

/** Indices into MediaPipe's 468(+10 iris) face landmark set. */
object FaceIdx {
    const val NOSE_TIP = 1
    const val FOREHEAD_TOP = 10
    const val CHIN = 152
    const val RIGHT_EDGE = 234   // right face edge of the person (image left, unmirrored still)
    const val LEFT_EDGE = 454    // left face edge of the person (image right)
    const val RIGHT_CHEEK = 205
    const val LEFT_CHEEK = 425
    val FOREHEAD_SAMPLES = intArrayOf(151, 108, 337, 9)
    val CHEEK_SAMPLES = intArrayOf(205, 425, 50, 280)
    const val MESH_VERTEX_COUNT = 468
}

/**
 * Face landmarks of ONE face, normalised like MediaPipe: x,y in 0..1 of the image width/height,
 * z in the same scale as x (smaller = closer to the camera). Stored as xyz triplets.
 */
class FaceLandmarks(val xyz: FloatArray) {
    val count: Int get() = xyz.size / 3
    fun x(i: Int) = xyz[3 * i]
    fun y(i: Int) = xyz[3 * i + 1]
    fun z(i: Int) = xyz[3 * i + 2]

    /** Re-express the landmarks relative to a crop (pixel rectangle) of an image that is [imgW] x [imgH]. */
    fun rebased(imgW: Int, imgH: Int, cropX: Float, cropY: Float, cropW: Float, cropH: Float): FaceLandmarks {
        val out = FloatArray(xyz.size)
        for (i in 0 until count) {
            out[3 * i] = (x(i) * imgW - cropX) / cropW
            out[3 * i + 1] = (y(i) * imgH - cropY) / cropH
            out[3 * i + 2] = z(i) * imgW / cropW
        }
        return FaceLandmarks(out)
    }
}

data class HeadPose(val yawDeg: Float, val pitchDeg: Float, val rollDeg: Float)

/** Canonical face model data (see docs/ASSETS.md for the file format). [uv] is v-up (OBJ convention). */
class CanonicalFace(val uv: FloatArray, val xyz: FloatArray, val triangles: IntArray) {
    val vertexCount: Int get() = uv.size / 2

    companion object {
        fun parse(input: InputStream): CanonicalFace = DataInputStream(input.buffered()).use { d ->
            val n = d.readInt()
            val t = d.readInt()
            val uv = FloatArray(n * 2) { d.readFloat() }
            val xyz = FloatArray(n * 3) { d.readFloat() }
            val tri = IntArray(t * 3) { d.readUnsignedShort() }
            CanonicalFace(uv, xyz, tri)
        }
    }
}
