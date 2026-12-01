package com.moonmodel.studio.core.moves

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.PI_F
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.SceneKitEuler
import com.moonmodel.studio.core.math.Vec3

/**
 * 与 Moon Action FighterModel.buildSkeleton 完全相同的骨架（bulk = 1）。
 * root → body（悬浮 0.28 m）→ hips（0.95 m）→ 10 个关节。面朝 +Z，左侧 +X。
 * 这里只做正向运动学（渲染在 App 里用这些世界变换画胶囊体）。
 */
class Mannequin(var rootTransform: Mat4 = Mat4()) {
    enum class Part { body, hips, fistL, fistR }

    companion object {
        const val HOVER = 0.28f

        /** 关节父子关系与局部位置（与 docs/moonmove-format.md 的表一致）。 */
        val jointParent: Map<MAJoint, MAJoint?> = linkedMapOf(
            MAJoint.spine to null, MAJoint.head to MAJoint.spine,
            MAJoint.shoulderL to MAJoint.spine, MAJoint.elbowL to MAJoint.shoulderL,
            MAJoint.shoulderR to MAJoint.spine, MAJoint.elbowR to MAJoint.shoulderR,
            MAJoint.hipL to null, MAJoint.kneeL to MAJoint.hipL,
            MAJoint.hipR to null, MAJoint.kneeR to MAJoint.hipR,
        )
        val jointOffset: Map<MAJoint, Vec3> = linkedMapOf(
            MAJoint.spine to Vec3(0f, 0.07f, 0f), MAJoint.head to Vec3(0f, 0.74f, 0.01f),
            MAJoint.shoulderL to Vec3(0.27f, 0.47f, 0f), MAJoint.elbowL to Vec3(0f, -0.3f, 0f),
            MAJoint.shoulderR to Vec3(-0.27f, 0.47f, 0f), MAJoint.elbowR to Vec3(0f, -0.3f, 0f),
            MAJoint.hipL to Vec3(0.1f, -0.05f, 0f), MAJoint.kneeL to Vec3(0f, -0.44f, 0f),
            MAJoint.hipR to Vec3(-0.1f, -0.05f, 0f), MAJoint.kneeR to Vec3(0f, -0.44f, 0f),
        )
        val hipsOffset = Vec3(0f, 0.95f, 0f)
        val fistOffset = Vec3(0f, -0.32f, 0.01f)
    }

    var pose: Map<MAJoint, Vec3> = MoveEvaluator.defaultStance
        private set
    var bodyOffset: Vec3 = Vec3.ZERO
        private set
    var bodyRot: Vec3 = Vec3.ZERO
        private set

    private val world = HashMap<MAJoint, Mat4>()
    private var bodyWorld = Mat4()
    private var hipsWorld = Mat4()

    init { update() }

    /** 与 Moon Action Animator.write() 相同：写入的关节覆盖，未写入的保持原值。 */
    fun apply(s: MoveEvaluator.Sample) {
        val p = LinkedHashMap(pose)
        for ((j, v) in s.pose) p[j] = v
        pose = p
        bodyOffset = s.body
        bodyRot = s.rot
        update()
    }

    fun apply(pose: Map<MAJoint, Vec3>, body: Vec3 = Vec3.ZERO, rot: Vec3 = Vec3.ZERO) =
        apply(MoveEvaluator.Sample(pose, body, rot))

    private fun local(offset: Vec3, euler: Vec3?): Mat4 =
        Mat4.trs(offset, if (euler != null) SceneKitEuler.toQuat(euler) else Quat.IDENTITY, Vec3(1f))

    fun update() {
        bodyWorld = rootTransform * local(Vec3(0f, HOVER, 0f) + bodyOffset, bodyRot)
        hipsWorld = bodyWorld * local(hipsOffset, null)
        world.clear()
        for (j in MAJoint.entries) {
            val parent = jointParent[j]?.let { world[it] } ?: hipsWorld
            world[j] = parent * local(jointOffset.getValue(j), pose[j] ?: Vec3.ZERO)
        }
    }

    fun worldTransform(j: MAJoint): Mat4 = world.getValue(j)
    fun worldPosition(j: MAJoint): Vec3 = world.getValue(j).translation
    fun worldPoint(j: MAJoint, local: Vec3): Vec3 = world.getValue(j).transformPoint(local)

    val hipsTransform: Mat4 get() = hipsWorld
    val bodyTransform: Mat4 get() = bodyWorld
    val hips: Vec3 get() = hipsWorld.translation
    val fistL: Vec3 get() = worldPoint(MAJoint.elbowL, fistOffset)
    val fistR: Vec3 get() = worldPoint(MAJoint.elbowR, fistOffset)

    /** 父节点的世界旋转（摆姿势时把屏幕拖动换算到关节局部）。 */
    fun parentTransform(j: MAJoint): Mat4 = jointParent[j]?.let { world[it] } ?: hipsWorld
}

/** 预览用的靶子：在命中帧按受击反应做一个简短动作（与 iOS TargetDummy 相同）。 */
class TargetDummy(distance: Float = 1.25f) {
    val mannequin = Mannequin(Mat4.translation(Vec3(0f, 0f, distance)) * Mat4.trs(Vec3.ZERO, SceneKitEuler.toQuat(Vec3(0f, PI_F, 0f)), Vec3(1f)))
    private val stance = MoveEvaluator.defaultStance
    private var reaction: MoveEvaluator? = null
    private var reactionStart = 0.0

    init { mannequin.apply(stance) }

    fun react(kind: MAHitReact, heavy: Boolean, time: Double) {
        reaction = MoveEvaluator(reaction(kind, heavy), stance, juice = false)
        reactionStart = time
    }

    fun reset() {
        reaction = null
        mannequin.apply(stance)
    }

    fun update(time: Double) {
        val r = reaction ?: return
        val t = time - reactionStart
        if (t < 0) { mannequin.apply(stance); return }
        mannequin.apply(r.sample(t))
    }

    companion object {
        /** 受击动作（参考 Moon Action 的受击反应）。z 为身体后退（靶子朝向 -Z，后退 = 局部 -z）。 */
        fun reaction(kind: MAHitReact, heavy: Boolean): MAMove {
            val k = if (heavy) 1.4f else 1f
            fun v(x: Float, y: Float, z: Float) = Vec3(x, y, z)
            val keys: List<MAKey> = when (kind) {
                MAHitReact.head -> listOf(
                    MAKey(0.06, MAEase.snap, mapOf(MAJoint.spine to v(-0.35f * k, 0f, 0f), MAJoint.head to v(-0.5f * k, 0f, 0f)), v(0f, 0f, -0.12f * k)),
                    MAKey(0.3, pose = mapOf(MAJoint.spine to v(-0.1f, 0f, 0f)), body = v(0f, 0f, -0.15f * k)),
                )
                MAHitReact.gut -> listOf(
                    MAKey(0.06, MAEase.snap, mapOf(MAJoint.spine to v(0.7f * k, 0f, 0f), MAJoint.head to v(0.3f, 0f, 0f), MAJoint.kneeL to v(1.0f, 0f, 0f), MAJoint.kneeR to v(1.0f, 0f, 0f)), v(0f, -0.1f, -0.15f * k)),
                    MAKey(0.34, pose = mapOf(MAJoint.spine to v(0.4f, 0f, 0f)), body = v(0f, -0.05f, -0.18f * k)),
                )
                MAHitReact.spin -> listOf(
                    MAKey(0.08, MAEase.snap, mapOf(MAJoint.spine to v(0f, 0.6f, 0.2f)), v(0f, 0f, -0.14f * k), v(0f, 1.4f * k, 0f)),
                    MAKey(0.34, body = v(0f, 0f, -0.18f * k), rot = v(0f, 2 * PI_F, 0f)),
                )
                MAHitReact.trip -> listOf(
                    MAKey(0.1, MAEase.snap, mapOf(MAJoint.hipL to v(-1.2f, 0f, 0f), MAJoint.hipR to v(-1.0f, 0f, 0f)), v(0f, 0.1f, -0.1f), v(-1.2f, 0f, 0f)),
                    MAKey(0.4, body = v(0f, -0.9f, -0.2f), rot = v(-1.5f, 0f, 0f)),
                    MAKey(0.8, body = v(0f, -0.9f, -0.2f), rot = v(-1.5f, 0f, 0f)),
                )
                MAHitReact.slam -> listOf(
                    MAKey(0.08, MAEase.snap, mapOf(MAJoint.spine to v(0.9f, 0f, 0f), MAJoint.kneeL to v(1.6f, 0f, 0f), MAJoint.kneeR to v(1.6f, 0f, 0f)), v(0f, -0.5f, 0f)),
                    MAKey(0.5, pose = mapOf(MAJoint.spine to v(0.6f, 0f, 0f)), body = v(0f, -0.45f, -0.05f)),
                )
                MAHitReact.launch, MAHitReact.blast -> listOf(
                    MAKey(0.1, MAEase.snap, mapOf(MAJoint.spine to v(-0.6f, 0f, 0f), MAJoint.shoulderL to v(0.4f, 0f, 1.2f), MAJoint.shoulderR to v(0.4f, 0f, -1.2f)), v(0f, 0.6f * k, -0.4f * k), v(-0.8f, 0f, 0f)),
                    MAKey(0.45, body = v(0f, 0.9f * k, -0.9f * k), rot = v(-2.0f, 0f, 0f)),
                    MAKey(0.75, body = v(0f, 0f, -1.1f * k), rot = v(-2 * PI_F, 0f, 0f)),
                )
            }
            return MAMove(id = "react", name = kind.title, category = MACategory.other, blendOut = 0.3, hitReact = null, keys = keys)
        }
    }
}
