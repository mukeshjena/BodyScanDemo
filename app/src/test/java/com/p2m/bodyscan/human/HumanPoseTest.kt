package com.p2m.bodyscan.human

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanPoseTest {
    @Test fun armsComeDownAndPreviewIsWritten() {
        val dir = File("src/main/assets/human")
        val body = HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
        val rest = body.evaluate(HumanParams())
        val posed = HumanPosing.armsDown(body, rest, 14f, 14f)
        var maxXrest = 0f; var maxXposed = 0f
        for (i in 0 until body.vertexCount) { maxXrest = maxOf(maxXrest, Math.abs(rest[i * 3])); maxXposed = maxOf(maxXposed, Math.abs(posed[i * 3])) }
        println("armspan half rest=$maxXrest posed=$maxXposed")
        assertTrue(maxXposed < maxXrest * 0.6f)
        val out = File(System.getProperty("preview.dir") ?: "build/preview"); out.mkdirs()
        for ((name, p) in listOf("rest" to rest, "posed" to posed)) {
            val n = body.normals(p)
            val im = MeshPreview.render(p, n, body.indices, 500, 900, 0f); MeshPreview.writePng(File(out, "$name.png"), im.w, im.h, im.px)
        }
        println("PREVIEW " + out.absolutePath)
    }
}

class HumanFaceDump {
    @Test fun dump() {
        val dir = File("src/main/assets/human")
        val body = HumanBody(HumanAssets.load(File(dir, "human_mesh.bin").inputStream(), File(dir, "human_targets.bin").inputStream()))
        val rest = body.evaluate(HumanParams())
        val sb = StringBuilder("FACEDUMP\n")
        for (b in listOf("eye.L", "eye.R", "head", "jaw", "oris01", "oris02", "oris03.L", "oris03.R", "oris05", "oris06", "oris07.L", "special01", "special03", "special04", "neck03", "levator02.L")) {
            val h = HumanPoser.headOf(body, rest, b); val t = HumanPoser.tailOf(body, rest, b)
            sb.append("$b head=${h?.joinToString { "%.3f".format(it) }} tail=${t?.joinToString { "%.3f".format(it) }}\n")
        }
        // vertex extents of the head: nose tip (max z above neck), chin (min y of front vertices), top
        var noseZ = -9f; var noseY = 0f; var top = 0f
        for (i in 0 until body.vertexCount) { if (rest[i*3+1] > 1.5f && rest[i*3+2] > noseZ) { noseZ = rest[i*3+2]; noseY = rest[i*3+1] }; top = maxOf(top, rest[i*3+1]) }
        sb.append("nose tip y=$noseY z=$noseZ top=$top\n")
        println(sb)
    }
}
