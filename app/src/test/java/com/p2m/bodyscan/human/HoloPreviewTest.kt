package com.p2m.bodyscan.human

import com.p2m.bodyscan.measure.BodyMeasurements
import java.io.File
import org.junit.Test

class HoloPreviewTest {
    @Test fun write() {
        val dir = File("src/main/assets/human")
        val body = HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
        val out = File(System.getProperty("preview.dir") ?: "build/preview"); out.mkdirs()
        for ((name, hw) in listOf("male" to Triple(172f, 70f, 1f), "female" to Triple(165f, 58f, 0f))) {
            val (p, _) = HumanFitter.fit(body, BodyMeasurements.sample(hw.first, hw.second), hw.third)
            val rest = body.evaluate(p)
            val posed = HumanPosing.armsDown(body, rest, 12f, 12f)
            val nr = body.normals(posed)
            val px = HoloRenderer.render(posed, nr, body.indices, 657, 1168)
            MeshPreview.writePng(File(out, "holo_$name.png"), 657, 1168, px)
        }
        println("PREVIEW " + out.absolutePath)
    }
}
