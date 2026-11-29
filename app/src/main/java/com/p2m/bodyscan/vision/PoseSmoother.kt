package com.p2m.bodyscan.vision

/**
 * Smooths image and world landmarks with one [OneEuroFilter] per landmark and axis.
 * Visibility is passed through unchanged. Not thread safe: call from one thread.
 * After [resetAfterMissing] consecutive frames without a person the filters are reset.
 */
class PoseSmoother(
    minCutoff: Float = 1.2f,
    beta: Float = 0.08f,
    worldMinCutoff: Float = 0.8f,
    worldBeta: Float = 0.05f,
    private val resetAfterMissing: Int = 5,
) {
    private val img = Array(Lm.COUNT * 3) { OneEuroFilter(minCutoff, beta) }
    private val wld = Array(Lm.COUNT * 3) { OneEuroFilter(worldMinCutoff, worldBeta) }
    private var missing = 0

    fun reset() {
        img.forEach { it.reset() }
        wld.forEach { it.reset() }
        missing = 0
    }

    fun smooth(frame: PoseFrame): PoseFrame {
        if (!frame.hasPerson) {
            if (++missing >= resetAfterMissing) reset()
            return frame
        }
        missing = 0
        val t = frame.timestampMs / 1000.0
        val image = ArrayList<Landmark>(Lm.COUNT)
        val world = ArrayList<WorldLandmark>(Lm.COUNT)
        for (i in 0 until Lm.COUNT) {
            val l = frame.image[i]
            image.add(
                Landmark(
                    img[i * 3].filter(l.x, t), img[i * 3 + 1].filter(l.y, t),
                    img[i * 3 + 2].filter(l.z, t), l.visibility,
                )
            )
            val w = frame.world[i]
            world.add(
                WorldLandmark(
                    wld[i * 3].filter(w.x, t), wld[i * 3 + 1].filter(w.y, t),
                    wld[i * 3 + 2].filter(w.z, t), w.visibility,
                )
            )
        }
        return frame.copy(image = image, world = world)
    }
}
