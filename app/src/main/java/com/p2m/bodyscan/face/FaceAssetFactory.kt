package com.p2m.bodyscan.face

import android.graphics.Bitmap
import com.p2m.bodyscan.avatar.FaceAsset
import kotlin.math.sqrt

/**
 * Photo + landmarks -> [FaceAsset]. [fromPixels] is pure (JVM-testable); [fromBitmap] is a thin wrapper.
 *
 * Conventions of the produced asset:
 *  - texture: textureSize^2 ARGB, row 0 = top, straight (non-premultiplied) alpha, alpha 0 outside the face mesh and
 *    a soft ramp at the mesh boundary (hairline, jaw);
 *  - meshUvs: (u, v) with v measured from the TOP of the texture (v = 0 is texture row 0), i.e. 1 - canonical v;
 *  - meshVertices: 468 xyz triplets, head width (cheek edge to cheek edge) = 1, x right, y up, +z toward the viewer,
 *    centred on the mesh bounding box in x/y and with the cheek-edge plane at z = 0; the head pose measured from the
 *    photo (yaw/pitch/roll) is removed so the mesh looks straight at the viewer;
 *  - meshIndices: canonical triangles (counter-clockwise seen from +z).
 */
object FaceAssetFactory {

    fun fromBitmap(
        bitmap: Bitmap, landmarks: FaceLandmarks, canonical: CanonicalFace,
        textureSize: Int = 1024, featherFraction: Float = 0.035f,
    ): FaceAsset {
        val w = bitmap.width; val h = bitmap.height
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        return fromPixels(px, w, h, landmarks, canonical, textureSize, featherFraction)
    }

    fun fromPixels(
        argb: IntArray, w: Int, h: Int, landmarks: FaceLandmarks, canonical: CanonicalFace,
        textureSize: Int = 1024, featherFraction: Float = 0.035f,
        sourceFaceWidthPx: Float = -1f,
    ): FaceAsset {
        val n =FaceIdx.MESH_VERTEX_COUNT
        require(landmarks.count >= n && canonical.vertexCount == n) { "need $n landmarks" }

        val srcXY = FloatArray(n * 2)
        val dstXY = FloatArray(n * 2)
        val uvOut = FloatArray(n * 2)
        for (i in 0 until n) {
            srcXY[2 * i] = landmarks.x(i) * w
            srcXY[2 * i + 1] = landmarks.y(i) * h
            val u = canonical.uv[2 * i]; val v = 1f - canonical.uv[2 * i + 1]
            uvOut[2 * i] = u; uvOut[2 * i + 1] = v
            dstXY[2 * i] = u * textureSize; dstXY[2 * i + 1] = v * textureSize
        }
        val tex = IntArray(textureSize * textureSize)
        TriangleRasterizer.warp(argb, w, h, tex, textureSize, textureSize, srcXY, dstXY, canonical.triangles)
        TriangleRasterizer.feather(tex, textureSize, textureSize, textureSize * featherFraction)

        val srcFaceW = if (sourceFaceWidthPx >= 0f) sourceFaceWidthPx else FaceMath.faceWidthPx(landmarks, w, h)
        return FaceAsset(textureSize, tex, canonicalHeadFrame(landmarks, w, h), uvOut, canonical.triangles.copyOf(), srcFaceW)
    }

    /** Landmarks -> vertices in the canonical head frame (see class doc). */
    fun canonicalHeadFrame(lm: FaceLandmarks, w: Int, h: Int): FloatArray {
        val n = FaceIdx.MESH_VERTEX_COUNT
        fun p(i: Int) = floatArrayOf(lm.x(i) * w, lm.y(i) * h, lm.z(i) * w)
        val a = p(FaceIdx.RIGHT_EDGE); val b = p(FaceIdx.LEFT_EDGE)
        val ex = norm(floatArrayOf(b[0] - a[0], b[1] - a[1], b[2] - a[2]))
        val down = p(FaceIdx.CHIN).let { c -> val t = p(FaceIdx.FOREHEAD_TOP); floatArrayOf(c[0] - t[0], c[1] - t[1], c[2] - t[2]) }
        val d = dot(down, ex)
        val ey = norm(floatArrayOf(down[0] - d * ex[0], down[1] - d * ex[1], down[2] - d * ex[2]))
        val ez = floatArrayOf(ex[1] * ey[2] - ex[2] * ey[1], ex[2] * ey[0] - ex[0] * ey[2], ex[0] * ey[1] - ex[1] * ey[0])
        val width = sqrt((b[0] - a[0]) * (b[0] - a[0]) + (b[1] - a[1]) * (b[1] - a[1]) + (b[2] - a[2]) * (b[2] - a[2]))
        val mid = floatArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, (a[2] + b[2]) / 2)

        val out = FloatArray(n * 3)
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (i in 0 until n) {
            val q = p(i)
            val r = floatArrayOf(q[0] - mid[0], q[1] - mid[1], q[2] - mid[2])
            // local axes: ex right, ey down, ez away from the camera -> x right, y up, z toward the viewer
            val x = dot(r, ex) / width; val y = -dot(r, ey) / width; val z = -dot(r, ez) / width
            out[3 * i] = x; out[3 * i + 1] = y; out[3 * i + 2] = z
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        val cx = (minX + maxX) / 2; val cy = (minY + maxY) / 2
        for (i in 0 until n) { out[3 * i] -= cx; out[3 * i + 1] -= cy }
        return out
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(v: FloatArray): FloatArray {
        val l = sqrt(dot(v, v)).coerceAtLeast(1e-6f)
        return floatArrayOf(v[0] / l, v[1] / l, v[2] / l)
    }
}
