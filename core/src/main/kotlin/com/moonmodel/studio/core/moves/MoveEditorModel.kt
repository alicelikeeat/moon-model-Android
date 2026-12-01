package com.moonmodel.studio.core.moves

import com.moonmodel.studio.core.math.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 坐标轴锁定（手指编辑与人偶摆姿势共用）。 */
enum class AxisLock(val index: Int?) { free(null), x(0), y(1), z(2) }

/**
 * 打击动作编辑器的状态（iOS MoveEditorModel.swift 的移植）。招式是值类型，撤销 / 重做直接保存快照。
 * 纯逻辑，不依赖 Android；界面通过 [onChange] 刷新。
 */
class MoveEditorModel(
    move: MAMove,
    val stance: Map<MAJoint, Vec3> = MovePresets.stance(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    enum class PoseTool(val title: String, val titleEn: String) { joint("关节", "Joint"), bodyMove("身体位移", "Body move"), bodyTurn("身体旋转", "Body turn") }

    var move: MAMove = move
        private set
    var selectedKey: Int? = if (move.keys.isEmpty()) null else min(1, move.keys.size - 1)
        private set
    var selectedJoint: MAJoint? = null
    var playhead: Double = selectedKey?.let { move.keys[it].t } ?: 0.0
    var isPlaying = false
        private set
    var speed = 1.0
    var loopPlayback = true
    /** 预览时加上 Moon Action 的自动打击感（游戏里总是开启） */
    var juice = true
        set(v) { field = v; cachedEvaluator = null; changed() }
    var showDummy = true
    var tool = PoseTool.joint
    var axis = AxisLock.free
    var isDirty = false
    var statusMessage: String? = null
    var revision = 0
        private set
    var onChange: (() -> Unit)? = null

    private data class Snapshot(val name: String, val move: MAMove, val key: Int?)
    private val undoStack = ArrayList<Snapshot>()
    private val redoStack = ArrayList<Snapshot>()
    private var lastKey: String? = null
    private var lastTime = Long.MIN_VALUE / 2
    private var cachedEvaluator: MoveEvaluator? = null

    private fun changed() { revision += 1; onChange?.invoke() }

    // MARK: 撤销

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val undoCount get() = undoStack.size

    /** 修改招式；同一个 key 在 0.8 秒内的连续修改合并成一步（拖动滑杆 / 拖动关节）。 */
    fun edit(name: String, key: String? = null, change: (MAMove) -> MAMove) {
        val before = move
        val after = change(move)
        if (after == before) return
        val now = clock()
        if (!(key != null && key == lastKey && now - lastTime < 800)) {
            undoStack.add(Snapshot(name, before, selectedKey))
            if (undoStack.size > 200) undoStack.removeAt(0)
        }
        lastKey = key
        lastTime = now
        redoStack.clear()
        move = after
        cachedEvaluator = null
        isDirty = true
        changed()
    }

    /** 整体替换（例如从视频生成后打开），可撤销。 */
    fun replace(name: String, newMove: MAMove) = edit(name) { newMove }

    fun undo() {
        val s = undoStack.removeLastOrNull() ?: return
        redoStack.add(Snapshot(s.name, move, selectedKey))
        move = s.move
        selectedKey = s.key?.takeIf { it < move.keys.size }
        lastKey = null
        statusMessage = "撤销：${s.name}"
        isDirty = true
        cachedEvaluator = null
        changed()
    }

    fun redo() {
        val s = redoStack.removeLastOrNull() ?: return
        undoStack.add(Snapshot(s.name, move, selectedKey))
        move = s.move
        selectedKey = s.key?.takeIf { it < move.keys.size }
        lastKey = null
        statusMessage = "重做：${s.name}"
        isDirty = true
        cachedEvaluator = null
        changed()
    }

    // MARK: 采样

    /** 播放用（与游戏一致，可含打击感加工与收势）。 */
    val evaluator: MoveEvaluator
        get() = cachedEvaluator ?: MoveEvaluator(move, stance, juice).also { cachedEvaluator = it }

    val totalDuration: Double get() = max(0.3, evaluator.totalDuration)

    /** 当前画面应显示的姿态：播放中按时间采样；暂停且选中关键帧时显示该帧的完整姿态（未加工，便于编辑）。 */
    fun currentSample(): MoveEvaluator.Sample {
        val k = selectedKey
        if (!isPlaying && k != null && k < move.keys.size) {
            val key = MoveEvaluator.authoredPose(move, stance, move.keys[k].t)
            return MoveEvaluator.Sample(key.pose, key.body ?: Vec3.ZERO, key.rot ?: Vec3.ZERO)
        }
        return evaluator.sample(playhead)
    }

    /** 选中帧里某关节的有效值（没设置时沿用前面的帧）。 */
    fun effective(joint: MAJoint, index: Int): Vec3 {
        if (index >= move.keys.size) return stance[joint] ?: Vec3.ZERO
        return MoveEvaluator.authoredPose(move, stance, move.keys[index].t).pose[joint] ?: (stance[joint] ?: Vec3.ZERO)
    }

    fun effectiveBody(index: Int): Vec3 =
        if (index >= move.keys.size) Vec3.ZERO else MoveEvaluator.authoredPose(move, stance, move.keys[index].t).body ?: Vec3.ZERO

    fun effectiveRot(index: Int): Vec3 =
        if (index >= move.keys.size) Vec3.ZERO else MoveEvaluator.authoredPose(move, stance, move.keys[index].t).rot ?: Vec3.ZERO

    // MARK: 关键帧操作

    fun selectKey(index: Int?) {
        isPlaying = false
        selectedKey = index
        if (index != null && index < move.keys.size) playhead = move.keys[index].t
        changed()
    }

    private fun round2(t: Double) = (t * 100).roundHalfAway() / 100

    /** 在播放头位置插入一帧（复制该时刻的完整姿态）。 */
    fun addKey(time: Double? = null) {
        isPlaying = false
        var t = time ?: playhead
        t = max(0.02, round2(t))
        if (move.keys.any { abs(it.t - t) < 0.005 }) t = (move.keys.lastOrNull()?.t ?: 0.0) + 0.08
        val key = MoveEvaluator.authoredPose(move, stance, t)
        val insertAt = move.keys.indexOfFirst { it.t > t }.let { if (it < 0) move.keys.size else it }
        edit("添加关键帧") { m ->
            m.copy(keys = m.keys.toMutableList().apply { add(insertAt, MAKey(t, MAEase.out, key.pose, key.body, key.rot)) })
        }
        selectKey(insertAt)
    }

    fun deleteKey() {
        val k = selectedKey ?: return
        if (move.keys.size <= 1) return
        val t = move.keys[k].t
        edit("删除关键帧") { m ->
            m.copy(keys = m.keys.toMutableList().apply { removeAt(k) }, impact = if (abs(m.impact - t) < 1e-6) 0.0 else m.impact)
        }
        selectKey(min(k, move.keys.size - 1))
    }

    fun duplicateKey() {
        val k = selectedKey ?: return
        val next = if (k + 1 < move.keys.size) move.keys[k + 1].t else move.keys[k].t + 0.16
        val copy = move.keys[k].copy(t = round2((move.keys[k].t + next) / 2))
        if (copy.t <= move.keys[k].t) return
        edit("复制关键帧") { m -> m.copy(keys = m.keys.toMutableList().apply { add(k + 1, copy) }) }
        selectKey(k + 1)
    }

    /** 拖动关键帧改变时间（夹在前后两帧之间）；命中帧跟着走。 */
    fun moveKey(index: Int, time: Double) {
        if (index >= move.keys.size) return
        val lo = if (index > 0) move.keys[index - 1].t + 0.01 else 0.01
        val hi = if (index + 1 < move.keys.size) move.keys[index + 1].t - 0.01 else 20.0
        if (lo > hi) return
        val t = min(hi, max(lo, round2(time)))
        val old = move.keys[index].t
        edit("移动关键帧", key = "moveKey$index") { m ->
            m.copy(
                keys = m.keys.toMutableList().apply { this[index] = this[index].copy(t = t) },
                impact = if (abs(m.impact - old) < 1e-6) t else m.impact,
            )
        }
        playhead = t
    }

    private fun updateKey(name: String, key: String? = null, f: (MAKey) -> MAKey) {
        val k = selectedKey ?: return
        edit(name, key) { m -> m.copy(keys = m.keys.toMutableList().apply { this[k] = f(this[k]) }) }
    }

    fun setEase(ease: MAEase) = updateKey("缓动") { it.copy(ease = ease) }

    fun setImpactToSelected() {
        val k = selectedKey ?: return
        val t = move.keys[k].t
        edit("设为命中帧") { m ->
            m.copy(impact = t, keys = m.keys.toMutableList().apply { this[k] = this[k].copy(ease = MAEase.snap) })
        }
    }

    fun setJoint(joint: MAJoint, value: Vec3, coalesce: String? = null) {
        val k = selectedKey ?: return
        val v = value.copy(x = joint.clampX(value.x)).clamp(-6.9f, 6.9f)
        updateKey("调整${joint.title}", coalesce ?: "joint$k${joint.name}") { it.copy(pose = it.pose + (joint to v)) }
    }

    fun clearJoint(joint: MAJoint) = updateKey("沿用上一帧") { it.copy(pose = it.pose - joint) }

    fun setBody(value: Vec3, coalesce: String? = null) {
        val k = selectedKey ?: return
        updateKey("身体位移", coalesce ?: "body$k") { it.copy(body = value.clamp(-4.9f, 4.9f)) }
    }

    fun setRot(value: Vec3, coalesce: String? = null) {
        val k = selectedKey ?: return
        updateKey("身体旋转", coalesce ?: "rot$k") { it.copy(rot = value.clamp(-25f, 25f)) }
    }

    fun mirror() {
        edit("左右镜像") { it.mirrored() }
        selectedJoint = selectedJoint?.mirrored
    }

    /** 把选中帧整体设为架势（快速归位）。 */
    fun resetKeyToStance() = updateKey("恢复站姿") { it.copy(pose = stance, body = Vec3.ZERO, rot = Vec3.ZERO) }

    fun updateMeta(name: String, f: (MAMove) -> MAMove) = edit(name, key = "meta$name", change = f)

    // MARK: 播放

    private var hitStopRemaining = 0.0
    private var reacted = false
    var shakeAmount = 0f
        private set
    /** 命中帧触发（预览用：靶子受击、震屏）。 */
    var onImpact: ((MAHitReact, Boolean) -> Unit)? = null

    fun play() {
        if (playhead >= totalDuration - 1e-3) playhead = 0.0
        if (playhead < 1e-3) reacted = false
        isPlaying = true
        changed()
    }

    fun pause() {
        isPlaying = false
        changed()
    }

    /** 每帧调用。模拟 Moon Action 命中时的顿帧与震屏。 */
    fun tick(dt: Double) {
        shakeAmount = max(0f, shakeAmount - dt.toFloat() * 0.6f)
        if (!isPlaying) return
        if (hitStopRemaining > 0) {
            hitStopRemaining -= dt
            return
        }
        val before = playhead
        playhead += dt * speed
        val impact = move.impact
        if (impact > 0 && !reacted && before < impact && playhead >= impact) {
            reacted = true
            playhead = impact
            val heavy = move.category == MACategory.finisher
            hitStopRemaining = move.hitStop ?: (if (heavy) 0.1 else 0.06)
            shakeAmount = move.shake ?: (if (heavy) 0.09f else 0.025f)
            onImpact?.invoke(move.hitReact ?: MAHitReact.head, heavy)
        }
        if (playhead >= totalDuration + 0.35) {
            if (loopPlayback) {
                playhead = 0.0
                reacted = false
            } else {
                playhead = totalDuration
                isPlaying = false
            }
        }
    }

    fun markSaved() {
        isDirty = false
        statusMessage = "已保存"
        changed()
    }

    companion object {
        private fun Double.roundHalfAway(): Double = if (this >= 0) kotlin.math.floor(this + 0.5) else -kotlin.math.floor(-this + 0.5)

        fun blankId(now: Long = System.currentTimeMillis()) = "move${(now / 1000) % 1_000_000}"

        /** 三拍结构：蓄力 → 命中（爆发）→ 收势停顿 */
        fun blank(stance: Map<MAJoint, Vec3> = MovePresets.stance(), id: String = blankId()): MAMove {
            val wind = LinkedHashMap(stance).apply {
                put(MAJoint.spine, Vec3(0.1f, 0.35f, 0f))
                put(MAJoint.shoulderR, Vec3(-0.6f, 0f, -0.4f))
                put(MAJoint.elbowR, Vec3(-2.0f, 0f, 0f))
            }
            val hit = LinkedHashMap(stance).apply {
                put(MAJoint.spine, Vec3(0.25f, -0.5f, 0f))
                put(MAJoint.shoulderR, Vec3(-1.6f, 0f, -0.05f))
                put(MAJoint.elbowR, Vec3(-0.05f, 0f, 0f))
                put(MAJoint.hipR, Vec3(0.4f, 0f, -0.06f))
            }
            return MAMove(
                id = id, name = "新招式", category = MACategory.strike, impact = 0.12, blendOut = 0.16, hitReact = MAHitReact.head,
                keys = listOf(
                    MAKey(0.06, MAEase.out, wind, Vec3(0f, -0.03f, -0.05f)),
                    MAKey(0.12, MAEase.snap, hit, Vec3(0f, -0.04f, 0.18f)),
                    MAKey(0.2, MAEase.out, mapOf(MAJoint.spine to Vec3(0.25f, -0.5f, 0f)), Vec3(0f, -0.04f, 0.18f)),
                ),
            )
        }
    }
}
