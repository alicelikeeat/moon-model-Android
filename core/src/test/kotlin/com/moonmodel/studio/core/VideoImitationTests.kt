package com.moonmodel.studio.core

import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.motion.BodyFrame
import com.moonmodel.studio.core.motion.BodyPoint
import com.moonmodel.studio.core.motion.MotionToMove
import com.moonmodel.studio.core.motion.PoseRetargeter
import com.moonmodel.studio.core.moves.MACategory
import com.moonmodel.studio.core.moves.MAHitReact
import com.moonmodel.studio.core.moves.MAJoint
import com.moonmodel.studio.core.moves.Mannequin
import com.moonmodel.studio.core.moves.MoveEvaluator
import com.moonmodel.studio.core.moves.MovePresets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 视频模仿：用人偶正向运动学生成「已知答案」的关键点，验证换算与生成招式（对应 iOS VideoImitationTests.swift）。 */
class VideoImitationTests {
    /** 从人偶读出与姿态识别相同的关键点（髋中、肩中、头顶、肩肘腕、髋膝踝）。 */
    private fun bodyFrame(m: Mannequin): BodyFrame {
        val sl = m.worldPosition(MAJoint.shoulderL)
        val sr = m.worldPosition(MAJoint.shoulderR)
        return mapOf(
            BodyPoint.root to m.hips, BodyPoint.neck to (sl + sr) / 2f, BodyPoint.head to m.worldPoint(MAJoint.head, Vec3(0f, 0.25f, 0f)),
            BodyPoint.shoulderL to sl, BodyPoint.elbowL to m.worldPosition(MAJoint.elbowL), BodyPoint.wristL to m.fistL,
            BodyPoint.shoulderR to sr, BodyPoint.elbowR to m.worldPosition(MAJoint.elbowR), BodyPoint.wristR to m.fistR,
            BodyPoint.hipL to m.worldPosition(MAJoint.hipL), BodyPoint.kneeL to m.worldPosition(MAJoint.kneeL),
            BodyPoint.ankleL to m.worldPoint(MAJoint.kneeL, Vec3(0f, -0.44f, 0f)),
            BodyPoint.hipR to m.worldPosition(MAJoint.hipR), BodyPoint.kneeR to m.worldPosition(MAJoint.kneeR),
            BodyPoint.ankleR to m.worldPoint(MAJoint.kneeR, Vec3(0f, -0.44f, 0f)),
        )
    }

    private fun assertClose(a: BodyFrame, b: BodyFrame, points: List<BodyPoint>, tol: Float, msg: String) {
        for (p in points) {
            val x = assertNotNull(a[p], "missing $p")
            val y = assertNotNull(b[p], "missing $p")
            assertTrue(x.distance(y) < tol, "$msg: $p 偏差 ${x.distance(y)} m")
        }
    }

    @Test
    fun retargetRoundTripReproducesLimbPositions() {
        val m = Mannequin()
        m.apply(MoveEvaluator.defaultStance)
        val reference = bodyFrame(m)
        val retargeter = assertNotNull(PoseRetargeter.create(reference))
        assertEquals(1f, retargeter.scale, 0.01f, "人偶腿长 = 骨架腿长")

        data class Case(val name: String, val pose: Map<MAJoint, Vec3>, val body: Vec3, val yaw: Float)
        val cases = listOf(
            Case("站姿", MoveEvaluator.defaultStance, Vec3.ZERO, 0f),
            Case("刺拳命中", MoveEvaluator(MovePresets.move("jab")!!).sample(0.1).pose, Vec3(0f, -0.03f, 0.2f), 0f),
            Case("回旋踢 + 转身", MoveEvaluator(MovePresets.move("roundhouse")!!).sample(0.15).pose, Vec3(0f, 0.04f, 0.12f), -0.7f),
            Case("上勾拳蹲起", MoveEvaluator(MovePresets.move("uppercut")!!).sample(0.08).pose, Vec3(0f, -0.2f, 0f), 0.4f),
        )
        val points = listOf(
            BodyPoint.shoulderL, BodyPoint.shoulderR, BodyPoint.elbowL, BodyPoint.elbowR, BodyPoint.wristL, BodyPoint.wristR,
            BodyPoint.kneeL, BodyPoint.kneeR, BodyPoint.ankleL, BodyPoint.ankleR, BodyPoint.neck,
        )
        for (c in cases) {
            m.apply(c.pose, c.body, Vec3(0f, c.yaw, 0f))
            val target = bodyFrame(m)
            val r = assertNotNull(retargeter.retarget(target), c.name)
            assertEquals(c.yaw, r.rot.y, 0.02f, "${c.name} 转身")
            assertTrue(r.body.distance(c.body) < 0.02f, "${c.name} 身体位移 ${r.body}")
            val check = Mannequin()
            check.apply(r.pose, r.body, r.rot)
            assertClose(bodyFrame(check), target, points, 0.03f, c.name)
        }
    }

    @Test
    fun retargetHandlesMirrorAndMissingJoints() {
        val m = Mannequin()
        m.apply(MoveEvaluator.defaultStance)
        val retargeter = assertNotNull(PoseRetargeter.create(bodyFrame(m)))
        val jab = MoveEvaluator(MovePresets.move("jab")!!).sample(0.1).pose
        m.apply(jab)
        val original = m.fistL
        val r = assertNotNull(retargeter.retarget(bodyFrame(m), mirror = true))
        // 镜像后用右手出拳：右拳位置 = 原左拳位置的左右镜像
        val check = Mannequin()
        check.apply(r.pose, r.body, r.rot)
        val fist = check.fistR
        assertTrue(fist.z > 0.45f)
        assertTrue(fist.distance(Vec3(-original.x, original.y, original.z)) < 0.03f, "$fist vs $original")

        val partial = bodyFrame(m).toMutableMap()
        partial.remove(BodyPoint.wristL)
        partial.remove(BodyPoint.ankleR)
        val p = assertNotNull(retargeter.retarget(partial))
        assertNull(p.pose[MAJoint.elbowL], "缺手腕时不猜肘部")
        assertNotNull(p.pose[MAJoint.shoulderR])
    }

    /** 把 Moon Action 的直拳按 60 fps「拍成视频」（人偶关键点 + 随机丢帧），再生成招式。 */
    @Test
    fun buildMoveFromSyntheticClip() {
        val cross = MovePresets.move("cross")!!
        val ev = MoveEvaluator(cross)
        val m = Mannequin()
        val frames = ArrayList<BodyFrame?>()
        val times = ArrayList<Double>()
        val fps = 60.0
        val total = ev.totalDuration
        var i = 0
        while (i / fps <= total) {
            val t = i / fps
            m.apply(ev.sample(t))
            frames.add(if (i % 9 == 5) null else bodyFrame(m))   // 模拟识别失败
            times.add(t)
            i += 1
        }
        val out = MotionToMove.build(frames, times, fps, MotionToMove.Options(name = "视频直拳"))
        out.move.validate()
        assertEquals(MACategory.strike, out.move.category)
        assertTrue(out.move.keys.size <= 10)
        assertTrue(out.move.keys.size >= 3)
        assertEquals(BodyPoint.wristR, out.effector, "直拳用右手")
        // 命中帧接近原招式的命中时间（原招式从 t=0 开始，生成的招式第一帧在 0.06）
        assertEquals(cross.impact, out.move.impact - 0.06, 0.06)
        assertEquals(MAHitReact.head, out.move.hitReact)

        // 生成的招式（不加工）在命中帧的右拳位置与原视频一致
        m.apply(ev.sample(times[out.impactFrame]))
        val expected = m.fistR
        val gen = Mannequin()
        gen.apply(MoveEvaluator(out.move, juice = false).sample(out.move.impact))
        assertTrue(gen.fistR.distance(expected) < 0.06f, "${gen.fistR} vs $expected")
    }

    @Test
    fun upDirectionSnapsToCameraAxis() {
        assertEquals(Vec3(0f, 1f, 0f), MotionToMove.snapToAxis(Vec3(0.1f, 0.98f, -0.15f).normalized()))
        assertEquals(Vec3(-1f, 0f, 0f), MotionToMove.snapToAxis(Vec3(-0.9f, 0.2f, 0.1f).normalized()), "横握手机")
    }

    @Test
    fun keyframeReductionKeepsImpactAndEnds() {
        // 一条平滑曲线中间有个尖峰：必须保留首尾和尖峰
        val samples = ArrayList<MoveEvaluator.Sample>()
        val times = ArrayList<Double>()
        for (i in 0 until 40) {
            val pose = LinkedHashMap(MoveEvaluator.defaultStance)
            pose[MAJoint.shoulderR] = Vec3(if (i == 20) -1.6f else -0.75f, 0f, -0.35f)
            samples.add(MoveEvaluator.Sample(pose, Vec3.ZERO, Vec3.ZERO))
            times.add(i / 30.0)
        }
        val keys = MotionToMove.reduce(samples, times, listOf(0, 20, 39), 10, 0.1f)
        assertTrue(keys.contains(0) && keys.contains(20) && keys.contains(39))
        assertTrue(keys.size <= 10)
    }

    @Test
    fun oneEuroKeepsStillPointsAndFollowsFastMotion() {
        val times = (0 until 30).map { it / 30.0 }
        val still = times.map { mapOf(BodyPoint.root to Vec3(0f, 1f, 0f)) }
        val f = MotionToMove.oneEuro(still, times)
        assertTrue(f.all { it.getValue(BodyPoint.root).distance(Vec3(0f, 1f, 0f)) < 1e-5f })
        val (filled, t2) = MotionToMove.fillGaps(listOf(null, still[0], null, still[1], null), listOf(0.0, 0.1, 0.2, 0.3, 0.4))
        assertEquals(3, filled.size)
        assertEquals(listOf(0.1, 0.2, 0.3), t2)
    }
}
