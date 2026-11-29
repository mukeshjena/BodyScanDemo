package com.p2m.bodyscan.avatar

import com.p2m.bodyscan.measure.ColorPalette
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Which tint a body part uses. */
enum class PartMaterial { SKIN, HAIR, TOP, BOTTOM, SHOES, EYE_WHITE, IRIS, BROW, LIPS, SHIRT, TIE, PHOTO }

/** A joint of the skeleton in rest pose (world position, feet on y = 0, +z is the front of the avatar). */
class AvatarJoint(
    val name: String,
    val parent: String?,
    val world: V3,
    /** Rotation applied to the node for the slight A-pose (children follow). */
    val pose: Quat = Quat.IDENTITY,
)

/** A mesh in the local frame of [joint] (rest orientation, origin at the joint). */
class AvatarPart(val id: String, val joint: String, val material: PartMaterial, val mesh: MeshData)

/** Head dimensions in the head joint frame (origin = head ellipsoid centre). */
class HeadDims(val rx: Float, val ry: Float, val rz: Float, val lowerTaper: Float) {
    val width: Float get() = rx * 2f

    /** z of the skull surface in front of (x, y) (0 outside the silhouette). */
    fun surfaceZ(x: Float, y: Float): Float {
        val f = taper(y)
        val t = 1f - (x / (rx * f)) * (x / (rx * f)) - (y / ry) * (y / ry)
        return if (t <= 0f) 0f else rz * f * sqrt(t)
    }

    /** Horizontal scale of the skull at height [y] (jaw narrowing), matches [Ellipsoid.build]. */
    fun taper(y: Float): Float = if (y < 0f) 1f - lowerTaper * (y / ry) * (y / ry) else 1f

    /** Half width of the skull silhouette at height [y]. */
    fun halfWidthAt(y: Float): Float = rx * taper(y)
}

/**
 * Everything the builder needs, in metres. Joint positions are in rest pose before the A-pose rotations.
 * Pure data: fully unit-testable without Filament.
 */
class AvatarLayout(
    val heightM: Float,
    val girth: Float,
    val limbGirth: Float,
    val joints: List<AvatarJoint>,
    val head: HeadDims,
    val headCenter: V3,
    val chinY: Float,
    val neckRadius: Float,
    val crotchY: Float,
    val shoulderTopY: Float,
    val shoulderHalfWidth: Float,
    val hipRadiusX: Float,
    val hipRadiusZ: Float,
    val waistRadiusX: Float,
    val waistRadiusZ: Float,
    val chestRadiusX: Float,
    val chestRadiusZ: Float,
    val upperArmLen: Float,
    val foreArmLen: Float,
    val upperArmRTop: Float,
    val upperArmRBottom: Float,
    val foreArmRTop: Float,
    val foreArmRBottom: Float,
    val handLen: Float,
    val thighLen: Float,
    val shinLen: Float,
    val thighRTop: Float,
    val thighRBottom: Float,
    val shinRTop: Float,
    val shinRBottom: Float,
    val ankleY: Float,
    val footLen: Float,
    val footWidth: Float,
    val torso: com.p2m.bodyscan.measure.TorsoProfile? = null,
    val headProfile: com.p2m.bodyscan.measure.HeadProfile? = null,
) {
    fun joint(name: String): AvatarJoint = joints.first { it.name == name }
    fun worldOf(name: String): V3 = joint(name).world

    /** World position of a joint after applying the A-pose rotations of all its ancestors (and itself for children). */
    fun posedWorld(name: String): V3 {
        val j = joint(name)
        val parentName = j.parent ?: return j.world
        val p = joint(parentName)
        val parentPosed = posedWorld(parentName)
        val localRest = j.world - p.world
        return parentPosed + posedRotation(parentName).rotate(localRest)
    }

    /** Cumulative rotation of a joint (own pose times ancestors). */
    fun posedRotation(name: String): Quat {
        val j = joint(name)
        val parentRot = j.parent?.let { posedRotation(it) } ?: Quat.IDENTITY
        return parentRot * j.pose
    }
}

object AvatarGeometry {
    const val SEGMENTS = 28

    // Depth : width ratios of the body ellipses (fixed, plan section 8 Stage A).
    const val CHEST_RATIO = 0.66f
    const val WAIST_RATIO = 0.74f
    const val HIP_RATIO = 0.72f

    const val ARM_ABDUCTION_DEG = 11f
    const val ELBOW_BEND_DEG = -7f
    const val LEG_ABDUCTION_DEG = 2.5f

    private fun clampF(v: Float, lo: Float, hi: Float) = max(lo, min(hi, v))

    fun layout(p: AvatarParams): AvatarLayout {
        val h = clampF(p.heightCm, 100f, 230f) / 100f
        val mass = clampF(p.massFactor, 0.7f, 1.5f)
        val girth = 1f + (mass - 1f) * 0.3f
        val chestC = clampF(p.chestCm, 55f, 170f) / 100f * girth
        val waistC = clampF(p.waistCm, 45f, 170f) / 100f * girth
        val hipC = clampF(p.hipCm, 55f, 170f) / 100f * girth
        val thighC = clampF(p.thighCm, 30f, 95f) / 100f * girth
        val shoulderW = clampF(p.shoulderWidthCm, 28f, 65f) / 100f
        val armLen = clampF(p.armLengthCm, 35f, 90f) / 100f
        val legRaw = clampF(p.legLengthCm, 50f, 120f) / 100f
        val torsoRaw = clampF(p.torsoLengthCm, 30f, 80f) / 100f

        // Vertical budget: head + neck are proportional to height, legs and torso share the rest.
        val hh = h / 7.5f
        val chinY = h - hh
        val neckVisible = 0.035f * h
        val avail = chinY - neckVisible
        val torsoSpanRaw = torsoRaw + 0.09f * h
        val s = avail / (legRaw + torsoSpanRaw)
        val crotchY = legRaw * s
        val shoulderTopY = avail

        // Girth from circumference, fixed depth:width ratios.
        val hipA = Ellipse.semiWidthFromCircumference(hipC, HIP_RATIO)
        val waistA = Ellipse.semiWidthFromCircumference(waistC, WAIST_RATIO)
        val chestA = Ellipse.semiWidthFromCircumference(chestC, CHEST_RATIO)
        val hipB = hipA * HIP_RATIO
        val waistB = waistA * WAIST_RATIO
        val chestB = chestA * CHEST_RATIO

        val limbG = clampF(chestC / girth / (0.54f * h), 0.8f, 1.45f) * girth

        // Head.
        val head = HeadDims(rx = 0.34f * hh, ry = hh / 2f, rz = 0.43f * hh, lowerTaper = 0.22f)
        val headCenter = V3(0f, chinY + hh / 2f, 0f)
        val neckR = 0.0300f * h * sqrt(girth)

        // Arms.
        val shoulderY = shoulderTopY - 0.03f * h
        val upperLen = armLen * 0.53f
        val foreLen = armLen * 0.47f
        val uaTop = 0.0250f * h * limbG
        val uaBot = 0.0205f * h * limbG
        val faTop = 0.0195f * h * limbG
        val faBot = 0.0135f * h * limbG
        val shoulderX = max(0.06f, shoulderW / 2f - uaTop * 0.45f)
        val handLen = 0.105f * h

        // Legs.
        val hipJointY = crotchY + 0.045f * h
        val ankleY = 0.04f * h
        val legSpan = hipJointY - ankleY
        val thighLen = legSpan * 0.5f
        val shinLen = legSpan - thighLen
        val thighRT = clampF(thighC / (2f * PI.toFloat()), 0.04f, 0.14f)
        val hipX = hipA * 0.5f
        val footLen = 0.15f * h
        val footW = 0.058f * h

        // Swing the arms out far enough that the hands clear the hips (wide hips / belly need a bigger angle).
        val hipHalf = max(hipA, p.torso?.at(0f)?.get(0) ?: 0f)
        val needSin = ((hipHalf + 0.035f * h - shoulderX) / armLen).coerceIn(0f, 0.5f)
        val armDeg = max(ARM_ABDUCTION_DEG, Math.toDegrees(kotlin.math.asin(needSin).toDouble()).toFloat()).coerceAtMost(30f)
        val armL = Quat.aroundZ(armDeg)
        val armR = Quat.aroundZ(-armDeg)
        val elbow = Quat.aroundX(ELBOW_BEND_DEG)
        val legL = Quat.aroundZ(LEG_ABDUCTION_DEG)
        val legR = Quat.aroundZ(-LEG_ABDUCTION_DEG)

        val hipsPos = V3(0f, hipJointY, 0f)
        val neckPos = V3(0f, shoulderTopY - 0.02f * h, 0f)
        val headPos = V3(0f, chinY + 0.01f * h, 0f)
        val joints = ArrayList<AvatarJoint>()
        joints += AvatarJoint("root", null, V3.ZERO)
        joints += AvatarJoint("hips", "root", hipsPos)
        joints += AvatarJoint("neck", "hips", neckPos)
        joints += AvatarJoint("head", "neck", headPos)
        for ((side, sx) in listOf("L" to 1f, "R" to -1f)) {
            val abd = if (sx > 0) armL else armR
            val legAbd = if (sx > 0) legL else legR
            val shoulder = V3(sx * shoulderX, shoulderY, 0f)
            val elbowPos = shoulder + V3(0f, -upperLen, 0f)
            val wristPos = elbowPos + V3(0f, -foreLen, 0f)
            joints += AvatarJoint("shoulder_$side", "hips", shoulder, abd)
            joints += AvatarJoint("elbow_$side", "shoulder_$side", elbowPos, elbow)
            joints += AvatarJoint("wrist_$side", "elbow_$side", wristPos)
            val hip = V3(sx * hipX, hipJointY, 0f)
            val knee = hip + V3(0f, -thighLen, 0f)
            val ankle = knee + V3(0f, -shinLen, 0f)
            joints += AvatarJoint("hip_$side", "hips", hip, legAbd)
            joints += AvatarJoint("knee_$side", "hip_$side", knee)
            joints += AvatarJoint("ankle_$side", "knee_$side", ankle)
        }
        return AvatarLayout(
            heightM = h, girth = girth, limbGirth = limbG, joints = joints, head = head, headCenter = headCenter,
            chinY = chinY, neckRadius = neckR, crotchY = crotchY, shoulderTopY = shoulderTopY,
            shoulderHalfWidth = shoulderW / 2f,
            hipRadiusX = hipA, hipRadiusZ = hipB, waistRadiusX = waistA, waistRadiusZ = waistB,
            chestRadiusX = chestA, chestRadiusZ = chestB,
            upperArmLen = upperLen, foreArmLen = foreLen,
            upperArmRTop = uaTop, upperArmRBottom = uaBot, foreArmRTop = faTop, foreArmRBottom = faBot,
            handLen = handLen,
            thighLen = thighLen, shinLen = shinLen,
            thighRTop = thighRT, thighRBottom = thighRT * 0.62f,
            shinRTop = thighRT * 0.60f, shinRBottom = thighRT * 0.40f,
            ankleY = ankleY, footLen = footLen, footWidth = footW, torso = p.torso, headProfile = p.headProfile,
        )
    }

    // ---- Torso -----------------------------------------------------------------------------------------------

    private fun catmull(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * ((2f * p1) + (-p0 + p2) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t2 + (-p0 + 3f * p1 - 3f * p2 + p3) * t3)
    }

    private class Key(val t: Float, val rx: Float, val rz: Float)

    /** Torso key rings (t = 0 at the crotch, 1 at the shoulder top), smoothly interpolated into [count] sections. */
    fun torsoSections(l: AvatarLayout, count: Int = 26): List<LoftSection> {
        val span = l.shoulderTopY - l.crotchY
        val sw = l.shoulderHalfWidth
        val keys = listOf(
            Key(-0.06f, l.hipRadiusX * 0.50f, l.hipRadiusZ * 0.50f),
            Key(0.00f, l.hipRadiusX * 0.86f, l.hipRadiusZ * 0.86f),
            Key(0.13f, l.hipRadiusX, l.hipRadiusZ),
            Key(0.43f, l.waistRadiusX, l.waistRadiusZ),
            Key(0.72f, l.chestRadiusX, l.chestRadiusZ),
            Key(0.91f, max(l.chestRadiusX, sw * 0.80f), l.chestRadiusZ * 0.90f),
            Key(1.00f, max(l.chestRadiusX * 0.7f, sw * 0.55f), l.chestRadiusZ * 0.62f),
            Key(1.05f, l.neckRadius * 1.5f, l.neckRadius * 1.3f),
        )
        val out = ArrayList<LoftSection>(count)
        val t0 = keys.first().t
        val t1 = keys.last().t
        for (i in 0 until count) {
            val t = t0 + (t1 - t0) * i / (count - 1)
            var seg = 0
            while (seg < keys.size - 2 && t > keys[seg + 1].t) seg++
            val a = keys[max(0, seg - 1)]
            val b = keys[seg]
            val c = keys[seg + 1]
            val d = keys[min(keys.size - 1, seg + 2)]
            val u = ((t - b.t) / (c.t - b.t)).coerceIn(0f, 1f)
            val rx = max(0.005f, catmull(a.rx, b.rx, c.rx, d.rx, u))
            val rz = max(0.005f, catmull(a.rz, b.rz, c.rz, d.rz, u))
            val y = l.crotchY + span * t
            out.add(applyProfile(l, y, rx, rz))
        }
        return out
    }

    // ---- Parts -----------------------------------------------------------------------------------------------

    private fun local(l: AvatarLayout, joint: String, worldMesh: MeshData): MeshData {
        val w = l.worldOf(joint)
        return worldMesh.translated(-w.x, -w.y, -w.z)
    }

    /** Generates every mesh of the mannequin in joint-local coordinates (no skin, hair cap and face are separate parts). */
    fun parts(l: AvatarLayout, palette: ColorPalette? = null): List<AvatarPart> {
        val parts = ArrayList<AvatarPart>()
        val seg = SEGMENTS
        val torso = torsoSections(l)
        val splitY = l.crotchY + (l.shoulderTopY - l.crotchY) * 0.30f
        val lowerSecs = torso.filter { it.y <= splitY + 0.0001f } + torsoAt(torso, splitY + 0.015f * l.heightM)
        val upperSecs = torsoAt(torso, splitY - 0.015f * l.heightM) + torso.filter { it.y > splitY }
        // Pants are a hair larger than the shirt so the hem reads as a waistband.
        val pelvis = LoftedMesh.build(lowerSecs, seg, capBottom = true).inflated(0.003f)
        val chest = LoftedMesh.build(upperSecs.sortedBy { it.y }, seg, capTop = true)
        parts += AvatarPart("pelvis", "hips", PartMaterial.BOTTOM, local(l, "hips", pelvis))
        parts += AvatarPart("torso", "hips", PartMaterial.TOP, local(l, "hips", chest))
        if (palette?.shirt != null) {
            // White shirt V at the collar, narrowing toward the belt (a thin patch lying on the torso surface).
            val shirt = frontPatch(l, torso, 0.60f, 0.965f, 0.0035f) { v -> l.shoulderHalfWidth * (0.10f + 0.34f * v) }
            parts += AvatarPart("shirt", "hips", PartMaterial.SHIRT, local(l, "hips", shirt))
            if (palette.tie != null) {
                val tie = frontPatch(l, torso, 0.50f, 0.93f, 0.0075f) { v -> l.shoulderHalfWidth * (if (v > 0.88f) 0.075f else 0.045f + 0.050f * v * v) }
                parts += AvatarPart("tie", "hips", PartMaterial.TIE, local(l, "hips", tie))
            }
        }

        // Neck.
        val neckTop = l.chinY + 0.03f * l.heightM
        val neckBase = l.shoulderTopY - 0.045f * l.heightM
        val neck = LoftedMesh.build(
            listOf(
                LoftSection(neckBase, l.neckRadius * 1.12f, l.neckRadius * 1.08f),
                LoftSection((neckBase + neckTop) / 2f, l.neckRadius, l.neckRadius * 0.98f, cz = 0.002f),
                LoftSection(neckTop, l.neckRadius * 0.95f, l.neckRadius * 0.95f, cz = 0.004f),
            ),
            seg, capTop = true, capBottom = true,
        )
        parts += AvatarPart("neck", "neck", PartMaterial.SKIN, local(l, "neck", neck))

        // Head: skull + hair cap, centred on the head ellipsoid.
        val hd = l.head
        val skull = Ellipsoid.build(hd.rx, hd.ry, hd.rz, slices = 36, stacks = 22, lowerTaper = hd.lowerTaper)
        val headW = l.worldOf("head")
        val skullLocal = skull.translated(l.headCenter.x - headW.x, l.headCenter.y - headW.y, l.headCenter.z - headW.z)
        val loft = l.headProfile?.let { headLoft(l, it) }
        parts += AvatarPart("skull", "head", PartMaterial.SKIN, loft ?: skullLocal)
        val hair = HairCap.build(hd.rx * 1.045f, hd.ry * 1.05f, hd.rz * 1.05f, slices = 40, stacks = 16)
            .translated(l.headCenter.x - headW.x, l.headCenter.y - headW.y + hd.ry * 0.012f, l.headCenter.z - headW.z - hd.rz * 0.02f)
        if (loft == null) parts += AvatarPart("hair", "head", PartMaterial.HAIR, hair)

        // Ears (small skin ellipsoids) make the profile read as a head.
        for ((side, sx) in listOf("L" to 1f, "R" to -1f)) {
            val ear = Ellipsoid.build(hd.rx * 0.10f, hd.ry * 0.13f, hd.rz * 0.07f, 12, 8)
                .translated(
                    l.headCenter.x - headW.x + sx * hd.rx * 0.98f,
                    l.headCenter.y - headW.y - hd.ry * 0.02f,
                    l.headCenter.z - headW.z - hd.rz * 0.05f,
                )
            parts += AvatarPart("ear_$side", "head", PartMaterial.SKIN, ear)
        }

        // Arms and legs, both sides (R is mirrored from L so symmetry is exact).
        for ((side, sx) in listOf("L" to 1f, "R" to -1f)) {
            val sleeveBulge = 0.03f
            val shoulderBall = Ellipsoid.build(l.upperArmRTop * 1.12f, l.upperArmRTop * 1.10f, l.upperArmRTop * 1.10f, 20, 12)
            parts += AvatarPart("deltoid_$side", "shoulder_$side", PartMaterial.TOP, shoulderBall)
            val upper = Capsule.build(l.upperArmLen, l.upperArmRTop, l.upperArmRBottom, sleeveBulge, seg, 6, 4)
            parts += AvatarPart("upperArm_$side", "shoulder_$side", PartMaterial.TOP, upper)
            val fore = Capsule.build(l.foreArmLen, l.foreArmRTop, l.foreArmRBottom, 0.06f, seg, 6, 4)
            parts += AvatarPart("foreArm_$side", "elbow_$side", if (palette?.longSleeves == true) PartMaterial.TOP else PartMaterial.SKIN, fore)
            val hand = handMesh(l).let { if (sx < 0) it.mirroredX() else it }
            parts += AvatarPart("hand_$side", "wrist_$side", PartMaterial.SKIN, hand)

            val thigh = Capsule.build(l.thighLen, l.thighRTop, l.thighRBottom, 0.05f, seg, 6, 5)
            parts += AvatarPart("thigh_$side", "hip_$side", PartMaterial.BOTTOM, thigh)
            val shin = Capsule.build(l.shinLen, l.shinRTop, l.shinRBottom, 0.10f, seg, 6, 5)
            parts += AvatarPart("shin_$side", "knee_$side", PartMaterial.BOTTOM, shin)
            parts += AvatarPart("shoe_$side", "ankle_$side", PartMaterial.SHOES, shoe(l))
        }
        return parts
    }

    private fun torsoAt(torso: List<LoftSection>, y: Float): List<LoftSection> {
        val yy = y.coerceIn(torso.first().y, torso.last().y)
        for (i in 0 until torso.size - 1) {
            val a = torso[i]; val b = torso[i + 1]
            if (yy in a.y..b.y) {
                val u = if (b.y > a.y) (yy - a.y) / (b.y - a.y) else 0f
                return listOf(LoftSection(yy, a.rx + (b.rx - a.rx) * u, a.rz + (b.rz - a.rz) * u))
            }
        }
        return emptyList()
    }

    /** Sneaker-like shoe in ankle-joint space (sole at y = -ankleY, toes toward +z). */
    fun shoe(l: AvatarLayout): MeshData {
        val h = l.heightM
        val rx0 = l.footWidth / 2f
        val rz0 = l.footLen / 2f
        val c0 = l.footLen / 2f - 0.045f * h               // heel sits behind the ankle
        val sole = -l.ankleY
        val hs = 0.040f * h                                // shoe height
        val ankleR = l.shinRBottom * 1.35f
        val secs = listOf(
            LoftSection(sole, rx0 * 0.80f, rz0 * 0.96f, 0f, c0),
            LoftSection(sole + hs * 0.14f, rx0, rz0, 0f, c0),
            LoftSection(sole + hs * 0.55f, rx0 * 0.96f, rz0 * 0.90f, 0f, c0 + rz0 * 0.04f),
            LoftSection(sole + hs * 0.95f, rx0 * 0.80f, rz0 * 0.62f, 0f, c0 - rz0 * 0.22f),
            LoftSection(sole + hs * 1.30f, ankleR * 1.05f, ankleR * 1.25f, 0f, 0.0f),
            LoftSection(0.022f * h, ankleR, ankleR, 0f, 0f),
        )
        return LoftedMesh.build(secs, 24, capBottom = true, capTop = true)
    }
}

/** A thin patch hugging the front of the torso between torso heights [t0]..[t1] (0 = crotch, 1 = shoulder top). */
internal fun AvatarGeometry.frontPatch(
    l: AvatarLayout, torso: List<LoftSection>, t0: Float, t1: Float, lift: Float, halfWidth: (Float) -> Float,
): MeshData {
    val rows = 18
    val cols = 9
    val pos = FloatArray(rows * cols * 3)
    val span = l.shoulderTopY - l.crotchY
    for (r in 0 until rows) {
        val v = r / (rows - 1f)
        val y = l.crotchY + span * (t0 + (t1 - t0) * v)
        val s = sectionAt(torso, y)
        val hw = halfWidth(v)
        for (c in 0 until cols) {
            val x = (c / (cols - 1f) * 2f - 1f) * hw
            val q = (x / s.rx).coerceIn(-0.98f, 0.98f)
            val z = s.cz + s.rz * kotlin.math.sqrt(1f - q * q) + lift
            val i = (r * cols + c) * 3
            pos[i] = x + s.cx; pos[i + 1] = y; pos[i + 2] = z
        }
    }
    val idx = ArrayList<Int>()
    for (r in 0 until rows - 1) for (c in 0 until cols - 1) {
        val a = r * cols + c; val b = a + 1; val d = a + cols; val e = d + 1
        idx += a; idx += b; idx += d
        idx += b; idx += e; idx += d
    }
    val ia = idx.toIntArray()
    return MeshData(pos, MeshData.smoothNormals(pos, ia), ia)
}

private fun sectionAt(torso: List<LoftSection>, y: Float): LoftSection {
    val yy = y.coerceIn(torso.first().y, torso.last().y)
    for (i in 0 until torso.size - 1) {
        val a = torso[i]; val b = torso[i + 1]
        if (yy in a.y..b.y) {
            val u = if (b.y > a.y) (yy - a.y) / (b.y - a.y) else 0f
            return LoftSection(yy, a.rx + (b.rx - a.rx) * u, a.rz + (b.rz - a.rz) * u, a.cx + (b.cx - a.cx) * u, a.cz + (b.cz - a.cz) * u)
        }
    }
    return torso.last()
}

/** Replaces the ring-model cross-section at height [y] by the measured profile (belly, chest depth, true width). */
private fun applyProfile(l: AvatarLayout, y: Float, rx: Float, rz: Float): LoftSection {
    val p = l.torso ?: return LoftSection(y, rx, rz)
    val hipY = l.worldOf("hip_L").y
    val shY = l.worldOf("shoulder_L").y
    val s = (y - hipY) / (shY - hipY)
    // Full weight over the torso, fading out toward the neck and below the crotch where the ring model joins other parts.
    val wgt = when {
        s > 1.04f -> 0f
        s > 0.92f -> (1.04f - s) / 0.12f
        s < -0.30f -> 0f
        s < -0.18f -> (s + 0.30f) / 0.12f
        else -> 1f
    }
    if (wgt <= 0f) return LoftSection(y, rx, rz)
    val v = p.at(s)
    val mx = (v[0]).coerceIn(rx * 0.6f, rx * 1.7f)
    val mz = ((v[1] + v[2]) / 2f).coerceIn(rz * 0.55f, rz * 1.9f)
    val cz = ((v[1] - v[2]) / 2f).coerceIn(-0.12f, 0.12f)
    return LoftSection(y, rx + (mx - rx) * wgt, rz + (mz - rz) * wgt, 0f, cz * wgt)
}

/**
 * Relaxed hanging hand of the avatar's LEFT side in wrist-joint space (+y up, hand along -y, palm toward -x, thumb
 * forward): flat palm, one finger block with a slight curl, and a thumb. Mirror it for the right hand.
 */
internal fun handMesh(l: AvatarLayout): MeshData {
    val len = l.handLen
    val palm = Ellipsoid.build(0.085f * len, 0.30f * len, 0.23f * len, 20, 14).translated(0f, -0.25f * len, 0f)
    val fingers = Ellipsoid.build(0.072f * len, 0.29f * len, 0.205f * len, 20, 14)
        .rotated(Quat.aroundX(-9f)).translated(0f, -0.62f * len, 0.025f * len)
    val thumb = Capsule.build(0.25f * len, 0.052f * len, 0.040f * len, 0f, 14, 4, 3)
        .rotated(Quat.aroundX(-38f)).translated(-0.045f * len, -0.10f * len, 0.15f * len)
    return MeshData.merge(listOf(palm, fingers, thumb))
}

/**
 * Head + hair as one lofted shape that follows the measured silhouette (hair volume, long hair, face length), in the
 * head-joint frame. A small pole at the top closes it into a dome; the bottom is hidden inside the neck / shoulders.
 */
internal fun headLoft(l: AvatarLayout, hp: com.p2m.bodyscan.measure.HeadProfile): MeshData {
    val hh = l.heightM / 7.5f
    val headW = l.worldOf("head")
    val d = l.head
    val secs = ArrayList<LoftSection>()
    for (i in 0 until hp.size) {
        val s = hp.s[i]
        if (s > 0.94f || s < 0.02f) continue          // hair hanging below the chin is not modelled yet
        val y = l.chinY + s * hh - headW.y
        // Baseline = the head ellipsoid (jaw narrows to the chin); the silhouette may only add modest hair volume to it.
        val yc = s * hh - hh / 2f
        val dome = kotlin.math.sqrt((1f - (yc / d.ry) * (yc / d.ry)).coerceIn(0.0004f, 1f))
        val baseX = d.halfWidthAt(yc) * dome
        val baseZ = d.rz * d.taper(yc) * dome
        val rx = hp.halfW[i].coerceIn(baseX * 0.92f, baseX * 1.28f)
        val zf = hp.zFront[i].coerceIn(baseZ * 0.92f, baseZ * 1.2f)
        val zb = hp.zBack[i].coerceIn(baseZ * 0.92f, baseZ * 1.5f)
        val rz = (zf + zb) / 2f
        // the ear line sits slightly behind the middle of the head
        secs += LoftSection(y, rx, rz, 0f, (zf - zb) / 2f - d.rz * 0.0f)
    }
    val last = secs.last()
    secs += LoftSection(l.chinY + hh * 0.985f - headW.y, last.rx * 0.55f, last.rz * 0.55f, 0f, last.cz)
    secs += LoftSection(l.chinY + hh * 1.0f - headW.y, last.rx * 0.12f, last.rz * 0.12f, 0f, last.cz)
    return LoftedMesh.build(secs.sortedBy { it.y }, AvatarGeometry.SEGMENTS, capBottom = true, capTop = true)
}
