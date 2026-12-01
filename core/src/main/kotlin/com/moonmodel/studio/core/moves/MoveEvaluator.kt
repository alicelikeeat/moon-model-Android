package com.moonmodel.studio.core.moves

import com.moonmodel.studio.core.math.PI_F
import com.moonmodel.studio.core.math.Vec3
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max

/**
 * Moon Action 动画器（MoonAction/Render/Animation.swift 的 Animator）的忠实移植，
 * 逐行对应 iOS 版 MoveEvaluator.swift：同样的轨道构建、缓动、打击感加工（juice）和自动收势。
 * 纯函数：给定时间返回 10 个关节角度、身体位移和身体旋转。
 *
 * @param juice 是否加上 Moon Action 自动的蓄力 / 过冲 / 收势（游戏里总是开启）
 */
class MoveEvaluator(
    authored: MAMove,
    val stance: Map<MAJoint, Vec3> = defaultStance,
    juice: Boolean = true,
) {
    data class Sample(val pose: Map<MAJoint, Vec3>, val body: Vec3, val rot: Vec3)

    private class Track(val times: DoubleArray, val values: Array<Vec3>, val eases: Array<MAEase>)

    /** 实际播放的版本（加工后、带收势帧）。 */
    val move: MAMove
    private val tracks: Map<MAJoint, Track>
    private val bodyTrack: Track
    private val rotTrack: Track

    /** 播放总时长（含收势）。 */
    val totalDuration: Double get() = move.keys.lastOrNull()?.t ?: 0.0

    init {
        var c = if (juice) juice(authored, stance) else authored
        // 自动回到架势（hold / loop 除外），旋转归整到最近的整圈
        if (!c.hold && !c.loop) {
            val lastRot = c.keys.lastOrNull { it.rot != null }?.rot ?: Vec3.ZERO
            val turn = 2 * PI_F
            val rest = Vec3(rounded(lastRot.x / turn) * turn, rounded(lastRot.y / turn) * turn, rounded(lastRot.z / turn) * turn)
            c = c.copy(keys = c.keys + MAKey(t = c.duration + c.blendOut, ease = MAEase.inOut, pose = stance, body = Vec3.ZERO, rot = rest))
        }
        move = c

        // 起始状态 = 架势（编辑器里每次都从站姿开始播放）
        val built = LinkedHashMap<MAJoint, Track>()
        for (j in MAJoint.entries) {
            val start = stance[j] ?: Vec3.ZERO
            val times = ArrayList<Double>().apply { add(0.0) }
            val values = ArrayList<Vec3>().apply { add(start) }
            val eases = ArrayList<MAEase>().apply { add(MAEase.linear) }
            var last = stance[j] ?: start
            c.keys.forEachIndexed { i, k ->
                val v = k.pose[j] ?: (if (i == 0) last else values.last())
                last = v
                times.add(max(k.t, 1e-3))
                values.add(unwrapNear(v, values.last()))
                eases.add(k.ease)
            }
            built[j] = Track(times.toDoubleArray(), values.toTypedArray(), eases.toTypedArray())
        }
        tracks = built

        fun channel(pick: (MAKey) -> Vec3?): Track {
            val times = ArrayList<Double>().apply { add(0.0) }
            val values = ArrayList<Vec3>().apply { add(Vec3.ZERO) }
            val eases = ArrayList<MAEase>().apply { add(MAEase.linear) }
            c.keys.forEachIndexed { i, k ->
                val v = pick(k) ?: (if (i == 0) Vec3.ZERO else values.last())
                times.add(max(k.t, 1e-3))
                values.add(v)
                eases.add(k.ease)
            }
            return Track(times.toDoubleArray(), values.toTypedArray(), eases.toTypedArray())
        }
        bodyTrack = channel { it.body }
        rotTrack = channel { it.rot }
    }

    fun sample(time: Double): Sample {
        val pose = LinkedHashMap<MAJoint, Vec3>()
        for ((j, tr) in tracks) pose[j] = sample(tr, time)
        return Sample(pose, sample(bodyTrack, time), sample(rotTrack, time))
    }

    companion object {
        /** Moon Action FighterModel.stancePose */
        val defaultStance: Map<MAJoint, Vec3> = linkedMapOf(
            MAJoint.spine to Vec3(0.1f, 0.25f, 0f), MAJoint.head to Vec3(0f, -0.2f, 0f),
            MAJoint.shoulderL to Vec3(-1.0f, 0f, 0.3f), MAJoint.elbowL to Vec3(-1.75f, 0f, 0f),
            MAJoint.shoulderR to Vec3(-0.75f, 0f, -0.35f), MAJoint.elbowR to Vec3(-1.95f, 0f, 0f),
            MAJoint.hipL to Vec3(-0.5f, 0f, 0.06f), MAJoint.kneeL to Vec3(0.85f, 0f, 0f),
            MAJoint.hipR to Vec3(0.2f, 0f, -0.06f), MAJoint.kneeR to Vec3(0.7f, 0f, 0f),
        )

        /** Swift Float.rounded()（四舍五入，远离 0）。 */
        private fun rounded(v: Float): Float = if (v >= 0) floor(v + 0.5f) else -floor(-v + 0.5f)

        private fun sample(tr: Track, time: Double): Vec3 {
            val lastT = tr.times.lastOrNull() ?: return Vec3.ZERO
            if (time >= lastT) return tr.values.last()
            var i = 1
            while (i < tr.times.size && tr.times[i] < time) i += 1
            val t0 = tr.times[i - 1]
            val t1 = tr.times[i]
            val x = ((time - t0) / max(1e-4, t1 - t0)).toFloat()
            return tr.values[i - 1].mix(tr.values[i], tr.eases[i].f(x))
        }

        private fun unwrapNear(v: Vec3, ref: Vec3): Vec3 {
            var o = v
            for (i in 0 until 3) {
                var c = o[i]
                while (c - ref[i] > PI_F) c -= 2 * PI_F
                while (c - ref[i] < -PI_F) c += 2 * PI_F
                o = o.with(i, c)
            }
            return o
        }

        /** Moon Action Animator.juice：命中前蓄力 ×1.3 并后撤下沉，命中帧过冲 ×1.18 并前冲，收势 +0.04 s。 */
        fun juice(input: MAMove, base: Map<MAJoint, Vec3>): MAMove {
            fun amp(pose: Map<MAJoint, Vec3>, k: Float): Map<MAJoint, Vec3> {
                val o = LinkedHashMap<MAJoint, Vec3>()
                for ((j, v) in pose) {
                    val b = base[j] ?: Vec3.ZERO
                    var a = b + (v - b) * k
                    a = when (j) {
                        MAJoint.elbowL, MAJoint.elbowR -> a.copy(x = minOf(0f, maxOf(-2.6f, a.x)))
                        MAJoint.kneeL, MAJoint.kneeR -> a.copy(x = maxOf(0f, minOf(2.6f, a.x)))
                        else -> a.clamp(-3.1f, 3.1f)
                    }
                    o[j] = a
                }
                return o
            }
            var c = input
            val iImpact = c.keys.indexOfFirst { abs(it.t - c.impact) < 1e-6 }
            if (c.impact > 0 && !c.loop && !c.hold && iImpact >= 0) {
                val keys = c.keys.toMutableList()
                for (i in 0 until iImpact) {
                    keys[i] = keys[i].copy(
                        pose = amp(keys[i].pose, 1.3f),
                        body = (keys[i].body ?: Vec3.ZERO) + Vec3(0f, -0.035f, -0.04f),
                    )
                }
                val k = keys[iImpact]
                keys[iImpact] = k.copy(pose = amp(k.pose, 1.18f), body = (k.body ?: Vec3.ZERO) + Vec3(0f, -0.02f, 0.07f))
                if (iImpact + 1 == keys.size) {
                    keys.add(k.copy(t = k.t + 0.07, ease = MAEase.out))
                }
                c = c.copy(keys = keys, blendOut = c.blendOut + 0.04)
            }
            return c
        }

        /** 在某个时间点「烘焙」出完整姿态（未加工），用于插入新关键帧。 */
        fun authoredPose(move: MAMove, stance: Map<MAJoint, Vec3>, time: Double): MAKey {
            val s = MoveEvaluator(move.copy(hold = true), stance, juice = false).sample(time)
            return MAKey(t = time, ease = MAEase.out, pose = s.pose, body = s.body, rot = s.rot)
        }
    }
}
