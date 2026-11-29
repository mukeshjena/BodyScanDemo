package com.p2m.bodyscan.human

enum class ViewKind { FRONT, BACK, SIDE }

/**
 * One captured photo ready for projection: upright, un-mirrored RGB with the background bled away, the person mask,
 * and the pose landmarks in pixels. [zSign] (side views): +1 when the person faces image-right. [nearLeft] (side
 * views): true when the camera sees the person's left side.
 */
class PhotoView(
    val kind: ViewKind, val w: Int, val h: Int, val px: IntArray, val mask: ByteArray,
    val lx: FloatArray, val ly: FloatArray, val minY: Int, val maxY: Int,
    val zSign: Float = 1f, val nearLeft: Boolean = true,
)

class PhotoViews(val front: PhotoView, val back: PhotoView?, val side: PhotoView?) {
    val all get() = listOfNotNull(front, back, side)
}
