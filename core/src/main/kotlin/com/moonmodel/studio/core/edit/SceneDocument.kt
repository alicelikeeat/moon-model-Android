package com.moonmodel.studio.core.edit

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.SceneKitEuler
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.AxisLock
import com.moonmodel.studio.core.scene.ImageCodec
import com.moonmodel.studio.core.scene.MImage
import com.moonmodel.studio.core.scene.MMaterial
import com.moonmodel.studio.core.scene.MMesh
import com.moonmodel.studio.core.scene.MNode
import com.moonmodel.studio.core.scene.MPrimitive
import com.moonmodel.studio.core.scene.MScene
import com.moonmodel.studio.core.scene.ModelReport
import com.moonmodel.studio.core.scene.OptimizationAction
import com.moonmodel.studio.core.scene.SceneAnalyzer
import com.moonmodel.studio.core.scene.SceneOptimizer
import com.moonmodel.studio.core.scene.TargetProfile
import kotlin.math.exp
import kotlin.math.ln

/** 撤销 / 重做栈。连续的同类修改（同一个 key、间隔很短，例如拖动滑杆）合并成一步（iOS EditHistory 的移植）。 */
class EditHistory(val limit: Int = 100, val coalesceMillis: Long = 800) {
    class Command(val name: String, val key: String?, val undo: () -> Unit, var redo: () -> Unit, var time: Long)

    val undoStack = ArrayList<Command>()
    val redoStack = ArrayList<Command>()

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val undoName get() = undoStack.lastOrNull()?.name
    val redoName get() = redoStack.lastOrNull()?.name

    /** 记录一个已经执行过的修改。 */
    fun record(name: String, key: String? = null, now: Long = System.currentTimeMillis(), undo: () -> Unit, redo: () -> Unit) {
        redoStack.clear()
        val last = undoStack.lastOrNull()
        if (key != null && last != null && last.key == key && now - last.time < coalesceMillis) {
            // 保留最早的 undo，只更新 redo
            last.redo = redo
            last.time = now
            return
        }
        undoStack.add(Command(name, key, undo, redo, now))
        while (undoStack.size > limit) undoStack.removeAt(0)
    }

    fun undo(): String? {
        val c = undoStack.removeLastOrNull() ?: return null
        c.undo()
        redoStack.add(c)
        return c.name
    }

    fun redo(): String? {
        val c = redoStack.removeLastOrNull() ?: return null
        c.redo()
        c.time = Long.MIN_VALUE / 2   // 重做后不再与新修改合并
        undoStack.add(c)
        return c.name
    }

    fun clear() { undoStack.clear(); redoStack.clear() }
}

/** 手指拖动 → 物体变换的纯数学部分（iOS Manipulator 的移植）。 */
object Manipulator {
    data class V2(val x: Float, val y: Float) { fun dot(o: V2) = x * o.x + y * o.y }

    /** 沿某个世界轴移动：把手指位移投影到该轴在屏幕上的方向。 */
    fun axisMove(drag: V2, axisScreen: V2, axis: Vec3, unit: Float): Vec3 {
        val len2 = axisScreen.dot(axisScreen)
        if (len2 <= 1e-6f) return Vec3.ZERO   // 轴正对屏幕时无法沿它拖动
        return axis * (unit * drag.dot(axisScreen) / len2)
    }

    /** 旋转：自由模式下横向拖动绕世界 Y、纵向拖动绕相机右方向；锁轴时横向拖动绕该轴。 */
    fun rotation(drag: V2, axis: Vec3?, cameraRight: Vec3, radiansPerPoint: Float = 0.01f): Quat {
        if (axis != null) return Quat.axisAngle(drag.x * radiansPerPoint, axis.normalized())
        val yaw = Quat.axisAngle(drag.x * radiansPerPoint, Vec3(0f, 1f, 0f))
        val right = if (cameraRight.length() > 1e-6f) cameraRight.normalized() else Vec3(1f, 0f, 0f)
        return Quat.axisAngle(drag.y * radiansPerPoint, right) * yaw
    }

    /** 缩放：向上拖动放大，向下缩小（指数曲线，左右对称）。 */
    fun scaleFactor(drag: V2, pointsPerDoubling: Float = 150f): Float =
        exp(-drag.y / pointsPerDoubling * ln(2f)).coerceIn(0.01f, 100f)

    /** 把缩放应用到起始缩放上：锁轴时只缩放该分量。 */
    fun applyScale(start: Vec3, factor: Float, axisIndex: Int?): Vec3 =
        if (axisIndex == null) start * factor else start.with(axisIndex, start[axisIndex] * factor)
}

/** 场景快照：优化会替换网格、材质、贴图、删除节点，撤销时直接放回（iOS SceneSnapshot 的移植）。 */
class SceneSnapshot(private val scene: MScene) {
    private class NodeState(val parent: MNode?, val children: List<MNode>, val mesh: MMesh?, val t: Vec3, val r: Quat, val s: Vec3, val hidden: Boolean)
    private val roots = scene.roots.toList()
    private val nodes = HashMap<MNode, NodeState>()
    private val prims = HashMap<MMesh, List<MPrimitive>>()
    private val primMaterial = HashMap<MPrimitive, MMaterial?>()
    private val images = HashMap<MImage, Pair<ByteArray, String>>()

    init {
        for (n in scene.allNodes()) {
            nodes[n] = NodeState(n.parent, n.children.toList(), n.mesh, n.translation, n.rotation, n.scale, n.hidden)
            n.mesh?.let { m -> prims[m] = m.primitives.toList(); m.primitives.forEach { primMaterial[it] = it.material } }
        }
        for (img in scene.images()) images[img] = Pair(img.bytes, img.mimeType)
    }

    fun restore() {
        scene.roots.clear(); scene.roots.addAll(roots)
        for ((n, st) in nodes) {
            n.parent = st.parent
            n.children.clear(); n.children.addAll(st.children)
            n.mesh = st.mesh; n.translation = st.t; n.rotation = st.r; n.scale = st.s; n.hidden = st.hidden
        }
        for ((m, list) in prims) { m.primitives.clear(); m.primitives.addAll(list) }
        for ((p, mat) in primMaterial) p.material = mat
        for ((img, data) in images) img.replace(data.first, data.second)
    }
}

/**
 * 模型编辑文档（iOS SceneDocument 的纯逻辑部分）：选择、变换、删除 / 复制 / 隐藏、材质、骨骼姿态、AI 优化，全部可撤销。
 * 渲染由 App 根据 [revision] 变化重新同步。
 */
class SceneDocument(val scene: MScene, var profile: TargetProfile = TargetProfile.mobile, private val clock: () -> Long = { System.currentTimeMillis() }) {
    enum class Tool(val title: String, val titleEn: String) { view("视角", "View"), move("移动", "Move"), rotate("旋转", "Rotate"), scale("缩放", "Scale") }

    val history = EditHistory()
    var selection: List<MNode> = emptyList()
        private set
    var tool = Tool.view
    var axis = AxisLock.free
    var report: ModelReport = SceneAnalyzer.analyze(scene, profile)
        private set
    var isEdited = false
        private set
    /** 结构变化（节点增删、网格替换）计数，渲染层据此重建 */
    var structureRevision = 0
        private set
    var revision = 0
        private set
    var statusMessage: String? = null
    var onChange: (() -> Unit)? = null

    /** 骨骼的绑定姿态（摆姿势 / 重置用） */
    private val restPose: Map<MNode, Quat> = scene.bones().associateWith { it.rotation }

    val primary: MNode? get() = selection.lastOrNull()

    private fun changed(structural: Boolean = false) {
        revision += 1
        if (structural) structureRevision += 1
        onChange?.invoke()
    }

    fun markEdited() { isEdited = true; changed() }

    fun reanalyze(newProfile: TargetProfile? = null) {
        newProfile?.let { profile = it }
        report = SceneAnalyzer.analyze(scene, profile)
        changed()
    }

    /** 执行一个修改并记录撤销。 */
    fun perform(name: String, structural: Boolean = false, key: String? = null, redo: () -> Unit, undo: () -> Unit) {
        redo()
        history.record(name, key, clock(), undo = { undo(); afterHistory(structural) }, redo = { redo(); afterHistory(structural) })
        isEdited = true
        if (structural) report = SceneAnalyzer.analyze(scene, profile)
        changed(structural)
    }

    private fun afterHistory(structural: Boolean) {
        selection = selection.filter { it.isAttached() }
        report = SceneAnalyzer.analyze(scene, profile)
        isEdited = true
        changed(structural)
    }

    fun undo() { history.undo()?.let { statusMessage = "撤销：$it / Undo: $it" }; changed(true) }
    fun redo() { history.redo()?.let { statusMessage = "重做：$it / Redo: $it" }; changed(true) }

    private fun MNode.isAttached(): Boolean {
        var n: MNode = this
        while (true) { val p = n.parent ?: return scene.roots.contains(n); n = p }
    }

    // MARK: 选择

    fun select(node: MNode?, additive: Boolean = false) {
        selection = when {
            node == null -> emptyList()
            additive && selection.contains(node) -> selection - node
            additive -> selection + node
            else -> listOf(node)
        }
        changed()
    }

    fun setSelection(nodes: List<MNode>) { selection = nodes; changed() }
    fun isSelected(n: MNode) = selection.contains(n)

    // MARK: 变换

    data class Trs(val t: Vec3, val r: Quat, val s: Vec3)
    fun trs(n: MNode) = Trs(n.translation, n.rotation, n.scale)
    private fun set(n: MNode, v: Trs) { n.translation = v.t; n.rotation = v.r; n.scale = v.s }

    /** 拖动结束后提交（拖动过程中 App 直接改节点，结束时记录一步撤销）。 */
    fun commitTransforms(nodes: List<MNode>, start: List<Trs>, name: String) {
        val end = nodes.map(::trs)
        if (end == start) return
        history.record(name, null, clock(), undo = { nodes.zip(start).forEach { (n, s) -> set(n, s) }; afterHistory(false) },
            redo = { nodes.zip(end).forEach { (n, s) -> set(n, s) }; afterHistory(false) })
        isEdited = true
        report = SceneAnalyzer.analyze(scene, profile)
        changed()
    }

    /** 面板里直接输入位置 / 旋转（度）/ 缩放；连续修改合并。 */
    fun setTransform(n: MNode, t: Vec3? = null, eulerDegrees: Vec3? = null, s: Vec3? = null, key: String = "transform") {
        val before = trs(n)
        val after = Trs(t ?: before.t, eulerDegrees?.let { SceneKitEuler.toQuat(it * (Math.PI.toFloat() / 180f)) } ?: before.r, s ?: before.s)
        if (after == before) return
        perform("变换 / Transform", key = "$key${System.identityHashCode(n)}", redo = { set(n, after) }, undo = { set(n, before) })
    }

    fun eulerDegrees(n: MNode): Vec3 = SceneKitEuler.fromQuat(n.rotation) * (180f / Math.PI.toFloat())

    fun resetTransform(nodes: List<MNode>) {
        val start = nodes.map(::trs)
        nodes.forEach { it.translation = Vec3.ZERO; it.rotation = Quat.IDENTITY; it.scale = Vec3(1f) }
        commitTransforms(nodes, start, "重置变换 / Reset transform")
    }

    // MARK: 结构

    private fun detach(n: MNode): Pair<MNode?, Int> {
        val p = n.parent
        val list = p?.children ?: scene.roots
        val i = list.indexOf(n)
        list.remove(n)
        n.parent = null
        return Pair(p, i)
    }

    private fun attach(n: MNode, parent: MNode?, index: Int) {
        val list = parent?.children ?: scene.roots
        n.parent = parent
        list.add(index.coerceIn(0, list.size), n)
    }

    fun delete(nodes: List<MNode>) {
        val targets = nodes.filter { n -> nodes.none { it !== n && it.isAncestorOf(n) } }
        if (targets.isEmpty()) return
        val places = HashMap<MNode, Pair<MNode?, Int>>()
        perform("删除 / Delete", structural = true, redo = {
            targets.forEach { places[it] = detach(it) }
            selection = emptyList()
        }, undo = {
            targets.reversed().forEach { n -> places[n]?.let { (p, i) -> attach(n, p, i) } }
        })
    }

    fun deleteSelection() = delete(selection)

    fun duplicate(nodes: List<MNode>) {
        val copies = nodes.map { it.cloneTree() }
        copies.forEach { it.translation = it.translation + Vec3(0.1f, 0f, 0f) }
        perform("复制 / Duplicate", structural = true, redo = {
            nodes.zip(copies).forEach { (orig, c) -> attach(c, orig.parent, (orig.parent?.children ?: scene.roots).indexOf(orig) + 1) }
            selection = copies
        }, undo = {
            copies.forEach { detach(it) }
            selection = nodes
        })
    }

    fun toggleHidden(nodes: List<MNode>) {
        val before = nodes.map { it.hidden }
        val target = !(nodes.firstOrNull()?.hidden ?: false)
        perform(if (target) "隐藏 / Hide" else "显示 / Show", structural = true,
            redo = { nodes.forEach { it.hidden = target } }, undo = { nodes.zip(before).forEach { (n, h) -> n.hidden = h } })
    }

    fun rename(n: MNode, name: String) {
        val old = n.name
        if (old == name) return
        perform("重命名 / Rename", key = "rename${System.identityHashCode(n)}", redo = { n.name = name }, undo = { n.name = old })
    }

    // MARK: 材质

    fun materials(): List<MMaterial> = scene.materials()

    /** 修改材质（滑杆连续修改合并为一步）。 */
    fun editMaterial(m: MMaterial, key: String, change: (MMaterial) -> Unit) {
        val before = m.copy()
        val after = m.copy().also(change)
        fun apply(src: MMaterial) {
            m.baseColor = src.baseColor.copyOf(); m.metallic = src.metallic; m.roughness = src.roughness; m.emissive = src.emissive
            m.emissiveStrength = src.emissiveStrength; m.alphaMode = src.alphaMode; m.doubleSided = src.doubleSided; m.unlit = src.unlit; m.name = src.name
        }
        perform("材质 / Material", structural = true, key = "mat$key${System.identityHashCode(m)}", redo = { apply(after) }, undo = { apply(before) })
    }

    // MARK: 骨骼

    val bones: List<MNode> get() = scene.bones()

    /** 相对绑定姿态的欧拉角偏移（度）。 */
    fun poseOffset(bone: MNode): Vec3 {
        val rest = restPose[bone] ?: return Vec3.ZERO
        return SceneKitEuler.fromQuat(rest.inverse * bone.rotation) * (180f / Math.PI.toFloat())
    }

    fun setPoseOffset(bone: MNode, degrees: Vec3) {
        val rest = restPose[bone] ?: bone.rotation
        val before = bone.rotation
        val after = rest * SceneKitEuler.toQuat(degrees * (Math.PI.toFloat() / 180f))
        perform("骨骼姿态 / Bone pose", key = "pose${System.identityHashCode(bone)}", redo = { bone.rotation = after }, undo = { bone.rotation = before })
    }

    fun resetPose() {
        val current = bones.associateWith { it.rotation }
        perform("重置姿态 / Reset pose", redo = { restPose.forEach { (b, q) -> b.rotation = q } }, undo = { current.forEach { (b, q) -> b.rotation = q } })
    }

    // MARK: 动画

    /** 把另一个文件里的动画加到当前模型（可撤销）。 */
    fun addAnimations(source: MScene): com.moonmodel.studio.core.scene.AnimationMerger.Result {
        val result = com.moonmodel.studio.core.scene.AnimationMerger.merge(scene, source)
        perform("导入动画 / Add animation", structural = true,
            redo = { scene.animations.addAll(result.added) },
            undo = { scene.animations.removeAll(result.added.toSet()) })
        return result
    }

    fun removeAnimation(index: Int) {
        val a = scene.animations.getOrNull(index) ?: return
        perform("删除动画 / Delete animation", structural = true,
            redo = { scene.animations.remove(a) }, undo = { scene.animations.add(index.coerceAtMost(scene.animations.size), a) })
    }

    // MARK: 优化

    fun apply(actions: List<OptimizationAction>, codec: ImageCodec?): List<String> {
        val snapshot = SceneSnapshot(scene)
        val log = SceneOptimizer.apply(actions, scene, codec)
        val after = SceneSnapshot(scene)
        history.record("AI 优化 / AI optimize", null, clock(), undo = { snapshot.restore(); selection = emptyList(); afterHistory(true) },
            redo = { after.restore(); selection = emptyList(); afterHistory(true) })
        isEdited = true
        selection = emptyList()
        report = SceneAnalyzer.analyze(scene, profile)
        changed(true)
        return log
    }

    fun worldMatrix(n: MNode): Mat4 = n.worldMatrix
}
