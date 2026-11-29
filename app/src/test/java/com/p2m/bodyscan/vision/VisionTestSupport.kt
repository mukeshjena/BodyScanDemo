package com.p2m.bodyscan.vision

/** Builds a plausible standing pose in normalized display coordinates for tests. */
object TestPoses {
    fun standing(
        cx: Float = 0.5f,
        top: Float = 0.1f,
        bottom: Float = 0.9f,
        visibility: Float = 0.95f,
        worldYawShoulderZ: Float = 0f,
        facingCamera: Boolean = true,
        t: Long = 0L,
    ): PoseFrame {
        val h = bottom - top
        val image = MutableList(Lm.COUNT) { Landmark(cx, top + h * 0.5f, 0f, visibility) }
        fun set(i: Int, dx: Float, fy: Float) {
            image[i] = Landmark(cx + dx, top + h * fy, 0f, visibility)
        }
        set(Lm.NOSE, 0f, 0.02f)
        set(Lm.L_SHOULDER, -0.08f, 0.2f); set(Lm.R_SHOULDER, 0.08f, 0.2f)
        set(Lm.L_HIP, -0.05f, 0.5f); set(Lm.R_HIP, 0.05f, 0.5f)
        set(Lm.L_KNEE, -0.05f, 0.75f); set(Lm.R_KNEE, 0.05f, 0.75f)
        set(Lm.L_ANKLE, -0.05f, 0.97f); set(Lm.R_ANKLE, 0.05f, 0.97f)
        set(Lm.L_HEEL, -0.05f, 1.0f); set(Lm.R_HEEL, 0.05f, 1.0f)
        val world = MutableList(Lm.COUNT) { WorldLandmark(0f, 0f, 0f, visibility) }
        val sx = if (facingCamera) 0.18f else -0.18f // L at +x, R at -x when facing camera
        world[Lm.L_SHOULDER] = WorldLandmark(sx, -0.4f, -worldYawShoulderZ / 2, visibility)
        world[Lm.R_SHOULDER] = WorldLandmark(-sx, -0.4f, worldYawShoulderZ / 2, visibility)
        return PoseFrame(t, image, world, 480, 640)
    }

    fun withVisibility(frame: PoseFrame, index: Int, v: Float): PoseFrame {
        val img = frame.image.toMutableList()
        img[index] = img[index].copy(visibility = v)
        return frame.copy(image = img)
    }

    fun withLandmark(frame: PoseFrame, index: Int, x: Float, y: Float): PoseFrame {
        val img = frame.image.toMutableList()
        img[index] = img[index].copy(x = x, y = y)
        return frame.copy(image = img)
    }
}
