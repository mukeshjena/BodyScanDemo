package com.p2m.bodyscan.human

import com.p2m.bodyscan.measure.BodyMeasurements
import java.io.File
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class HumanModelTest {
    private val body: HumanBody by lazy {
        val dir = File("src/main/assets/human")
        HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
    }

    @Test fun baseMeshIsHumanSized() {
        val p = body.evaluate(HumanParams())
        val h = body.heightM(p)
        val v = body.volumeLitres(p)
        val g = body.torsoGirths(p)
        println("neutral: height=$h volume=$v chest=${g.chest} waist=${g.waist} hip=${g.hip}")
        assertTrue("height $h", h in 1.5f..1.9f)
        assertTrue("volume $v", v in 40f..110f)
        assertTrue(g.chest in 0.7f..1.3f && g.waist in 0.55f..1.2f && g.hip in 0.7f..1.3f)
    }

    @Test fun fitMatchesTargets() {
        for ((h, w, gender) in listOf(Triple(170f, 65f, 0.5f), Triple(182f, 90f, 1f), Triple(160f, 52f, 0f), Triple(175f, 110f, 1f))) {
            val m = BodyMeasurements.sample(h, w)
            val (_, r) = HumanFitter.fit(body, m, gender)
            println("fit $h/$w g=$gender -> $r")
            assertEquals(h, r.heightCm, 1.0f)
            assertEquals(w, r.weightKg, w * 0.08f)
        }
    }
}

class HumanProfileDump {
    @Test fun dump() {
        val dir = File("src/main/assets/human")
        val body = HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
        val p = body.evaluate(HumanParams()); val h = body.heightM(p)
        val sb = StringBuilder("PROFILE ")
        var f = 0.40f
        while (f <= 0.88f) { sb.append("%.2f:%.0f ".format(f, body.girth(p, f * h) * 100)); f += 0.02f }
        println(sb)
    }
}
