package com.moonmodel.studio.core.motion

import com.moonmodel.studio.core.math.Mat3
import com.moonmodel.studio.core.math.PI_F
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.SceneKitEuler
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.MAJoint
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** 视频识别出的人体关键点（米）。 */
enum class BodyPoint {
    root, neck, head,
    shoulderL, elbowL, wristL, shoulderR, elbowR, wristR,
    hipL, kneeL, ankleL, hipR, kneeR, ankleR,
}

typealias BodyFrame = Map<BodyPoint, Vec3>

/**
 * 把人体关键点换算成 Moon Action 10 个关节的旋转（iOS PoseRetargeter.swift 的移植，算法相同）。
 *
 * 坐标：先用第一帧的骨盆建立「角色空间」——上 = upHint，+X = 角色左侧（左髋 − 右髋），+Z = 前方。
 * - 身体：偏航来自髋线方向；位移来自骨盆位移（按腿长换算到 Moon Action 骨架尺寸）
 * - 躯干：由「骨盆→颈」和肩线得到完整旋转（前倾、侧弯、扭转）
 * - 头：颈→头方向（不含转头）
 * - 肩 / 髋：摆动到上臂 / 大腿方向，再绕骨骼轴扭转，使肘 / 膝的弯曲平面与实际一致
 * - 肘 / 膝：只沿 X 轴弯曲（与 Moon Action 相同的限位）
 */
class PoseRetargeter private constructor(
    /** 视频坐标 → 角色空间 */
    val basis: Mat3,
    /** 第一帧骨盆位置 */
    val origin: Vec3,
    /** 视频米 → 骨架米 */
    val scale: Float,
) {
    data class Result(val pose: Map<MAJoint, Vec3>, val body: Vec3, val rot: Vec3)

    private var lastYaw = 0f
    private val lastTwist = HashMap<MAJoint, Float>()

    companion object {
        /** Moon Action 骨架的腿长（髋→膝 0.44 + 膝→脚踝 0.44）。 */
        const val RIG_LEG_LENGTH = 0.88f

        /**
         * @param reference 第一帧（用来确定朝向、原点和比例）
         * @param upHint 视频坐标里的「上」方向
         */
        fun create(reference: BodyFrame, upHint: Vec3 = Vec3(0f, 1f, 0f), legLength: Float? = null): PoseRetargeter? {
            val root = reference[BodyPoint.root] ?: return null
            val hl = reference[BodyPoint.hipL] ?: return null
            val hr = reference[BodyPoint.hipR] ?: return null
            val up = upHint.normalized()
            var left = hl - hr
            left -= up * left.dot(up)
            if (left.length() <= 1e-4f) return null
            left = left.normalized()
            val forward = left.cross(up)
            // 行向量为新坐标轴：p_char = basis * p_video
            val basis = Mat3.rows(left, up, forward)
            val leg = legLength ?: legLength(reference)
            return PoseRetargeter(basis, root, if (leg > 0.2f) RIG_LEG_LENGTH / leg else 1f)
        }

        fun legLength(f: BodyFrame): Float {
            fun len(a: BodyPoint, b: BodyPoint, c: BodyPoint): Float? {
                val p = f[a] ?: return null
                val q = f[b] ?: return null
                val r = f[c] ?: return null
                return (q - p).length() + (r - q).length()
            }
            val legs = listOfNotNull(len(BodyPoint.hipL, BodyPoint.kneeL, BodyPoint.ankleL), len(BodyPoint.hipR, BodyPoint.kneeR, BodyPoint.ankleR))
            return if (legs.isEmpty()) 0f else legs.sum() / legs.size
        }

        /** 有符号角：v1 → v2 绕 axis。 */
        private fun signedAngle(v1: Vec3, v2: Vec3, axis: Vec3): Float = atan2(v1.cross(v2).dot(axis), v1.dot(v2))

        private fun project(v: Vec3, n: Vec3): Vec3 = v - n * v.dot(n)

        /** 由正交基（列：x, y, z）得到旋转。 */
        private fun quat(x: Vec3, y: Vec3): Quat {
            val yy = y.normalized()
            var xx = project(x, yy)
            xx = if (xx.length() > 1e-5f) xx.normalized() else Vec3(1f, 0f, 0f)
            val zz = xx.cross(yy)
            return Quat.fromMat3(Mat3.columns(xx, yy, zz)).normalized()
        }
    }

    /** 肢体：返回（根关节局部旋转, 中间关节弯曲角）。手臂 / 腿的静止方向都朝 −Y；肘弯曲远端朝 +Z，膝朝 −Z。 */
    private fun limb(joint: MAJoint, parent: Quat, a: Vec3?, b: Vec3?, c: Vec3?, bendForward: Boolean): Pair<Quat, Float>? {
        if (a == null || b == null || c == null) return null
        val upper = b - a
        val lower = c - b
        if (upper.length() <= 1e-4f || lower.length() <= 1e-4f) return null
        val inv = parent.inverse
        val u = inv.act(upper.normalized()).normalized()
        val l = inv.act(lower.normalized()).normalized()
        val rest = Vec3(0f, -1f, 0f)
        val swing = Quat.fromTo(rest, u)
        val bend = acos(maxOf(-1f, minOf(1f, u.dot(l))))
        // 弯曲后远端在根关节局部（摆动前）空间里的预测方向
        val predictedRest = Vec3(0f, -cos(bend), if (bendForward) sin(bend) else -sin(bend))
        val predicted = swing.act(predictedRest)
        var twist = lastTwist[joint] ?: 0f
        if (bend > 0.17f) {   // 弯曲太小时扭转无法确定，沿用上一帧
            val p1 = project(predicted, u)
            val p2 = project(l, u)
            if (p1.length() > 1e-4f && p2.length() > 1e-4f) twist = signedAngle(p1.normalized(), p2.normalized(), u)
        }
        lastTwist[joint] = twist
        return Pair(Quat.axisAngle(twist, u) * swing, bend)
    }

    /** 换算一帧。缺失的关节不写入（沿用前后帧）。 */
    fun retarget(frame: BodyFrame, mirror: Boolean = false): Result? {
        val f = HashMap<BodyPoint, Vec3>()
        for ((k, p) in frame) {
            var v = basis * (p - origin)
            if (mirror) v = v.copy(x = -v.x)
            f[k] = v
        }
        if (mirror) {
            val pairs = listOf(
                BodyPoint.shoulderL to BodyPoint.shoulderR, BodyPoint.elbowL to BodyPoint.elbowR, BodyPoint.wristL to BodyPoint.wristR,
                BodyPoint.hipL to BodyPoint.hipR, BodyPoint.kneeL to BodyPoint.kneeR, BodyPoint.ankleL to BodyPoint.ankleR,
            )
            for ((l, r) in pairs) {
                val a = f[l]; val b = f[r]
                if (b != null) f[l] = b else f.remove(l)
                if (a != null) f[r] = a else f.remove(r)
            }
        }
        val root = f[BodyPoint.root] ?: return null

        // 身体：偏航 + 位移
        var yaw = lastYaw
        val hl = f[BodyPoint.hipL]
        val hr = f[BodyPoint.hipR]
        if (hl != null && hr != null) {
            val left = hl - hr
            if (Vec3(left.x, 0f, left.z).length() > 1e-4f) {
                yaw = atan2(-left.z, left.x)
                while (yaw - lastYaw > PI_F) yaw -= 2 * PI_F      // 连续（支持转身一整圈）
                while (yaw - lastYaw < -PI_F) yaw += 2 * PI_F
            }
        }
        lastYaw = yaw
        val bodyQ = Quat.axisAngle(yaw, Vec3(0f, 1f, 0f))
        val pose = LinkedHashMap<MAJoint, Vec3>()

        // 躯干
        var spineWorld = bodyQ
        val neck = f[BodyPoint.neck]
        val sl = f[BodyPoint.shoulderL]
        val sr = f[BodyPoint.shoulderR]
        if (neck != null && sl != null && sr != null) {
            // 髋→躯干关节有 0.07 m 固定偏移（不随躯干旋转），先换算到骨架尺寸再扣掉
            val upL = bodyQ.inverse.act(neck - root) * scale - Vec3(0f, 0.07f, 0f)
            val leftL = bodyQ.inverse.act(sl - sr)
            if (upL.length() > 1e-4f) {
                val q = quat(leftL, upL)
                pose[MAJoint.spine] = SceneKitEuler.fromQuat(q)
                spineWorld = bodyQ * q
            }
        }
        // 头
        val head = f[BodyPoint.head]
        if (neck != null && head != null && (head - neck).length() > 1e-4f) {
            val d = spineWorld.inverse.act(head - neck).normalized()
            pose[MAJoint.head] = SceneKitEuler.fromQuat(Quat.fromTo(Vec3(0f, 1f, 0f), d))
        }
        // 手臂（父节点为躯干）、腿（父节点为身体 / 髋）
        data class LimbSpec(val rootJ: MAJoint, val midJ: MAJoint, val a: BodyPoint, val b: BodyPoint, val c: BodyPoint, val parent: Quat, val forward: Boolean)
        val limbs = listOf(
            LimbSpec(MAJoint.shoulderL, MAJoint.elbowL, BodyPoint.shoulderL, BodyPoint.elbowL, BodyPoint.wristL, spineWorld, true),
            LimbSpec(MAJoint.shoulderR, MAJoint.elbowR, BodyPoint.shoulderR, BodyPoint.elbowR, BodyPoint.wristR, spineWorld, true),
            LimbSpec(MAJoint.hipL, MAJoint.kneeL, BodyPoint.hipL, BodyPoint.kneeL, BodyPoint.ankleL, bodyQ, false),
            LimbSpec(MAJoint.hipR, MAJoint.kneeR, BodyPoint.hipR, BodyPoint.kneeR, BodyPoint.ankleR, bodyQ, false),
        )
        for (s in limbs) {
            val (q, bend) = limb(s.rootJ, s.parent, f[s.a], f[s.b], f[s.c], s.forward) ?: continue
            val e = SceneKitEuler.fromQuat(q)
            pose[s.rootJ] = e.copy(x = s.rootJ.clampX(e.x))
            // 肘：x < 0 弯曲；膝：x > 0 弯曲
            val x = if (s.forward) -bend else bend
            pose[s.midJ] = Vec3(s.midJ.clampX(x), 0f, 0f)
        }
        return Result(pose, root * scale, Vec3(0f, yaw, 0f))
    }
}
