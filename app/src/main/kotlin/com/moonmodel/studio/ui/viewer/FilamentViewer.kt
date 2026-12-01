package com.moonmodel.studio.ui.viewer

import android.annotation.SuppressLint
import android.view.Choreographer
import android.view.MotionEvent
import android.view.SurfaceView
import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.View
import com.google.android.filament.utils.ModelViewer
import com.moonmodel.studio.core.edit.Manipulator
import com.moonmodel.studio.core.edit.SceneDocument
import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.AxisLock
import com.moonmodel.studio.core.scene.GlbExporter
import com.moonmodel.studio.core.scene.MNode
import com.moonmodel.studio.core.scene.MScene
import com.moonmodel.studio.core.scene.SceneEval
import com.moonmodel.studio.data.AndroidImageCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot

/** 整个 App 共用一个 Filament Engine。 */
object FilamentEngine {
    val engine: Engine by lazy { Engine.create() }
}

/**
 * Filament 视口：把 MScene 导出成未压缩 GLB（WebP 转 PNG）交给 gltfio 渲染；
 * 节点名改成 moon_n<序号>，用来把 Filament 实体对应回 MNode，拖动 / 骨骼姿态直接写 TransformManager。
 */
class FilamentViewer(val surfaceView: SurfaceView) : Choreographer.FrameCallback {
    val engine = FilamentEngine.engine
    val modelViewer = ModelViewer(surfaceView, engine)
    private val choreographer = Choreographer.getInstance()
    private var ibl: IndirectLight? = null
    private var scene: MScene? = null
    private var nodeOrder: List<MNode> = emptyList()
    private val entityOf = HashMap<MNode, Int>()
    private val nodeOfEntity = HashMap<Int, MNode>()
    /** 模型空间 → 视口（缩放到单位立方体、居中） */
    var unitTransform = Mat4()
        private set

    var document: SceneDocument? = null
    var onPick: ((MNode?) -> Unit)? = null
    var onFrame: (() -> Unit)? = null
    var onTransformEnd: (() -> Unit)? = null

    // 动画
    var playingAnimation: Int? = null
    var animationTime = 0f
    var animationSpeed = 1f
    var loopAnimation = true
    private var lastFrameNanos = 0L
    private var poseDirty = true

    init {
        val r = modelViewer.renderer
        r.clearOptions = r.clearOptions.apply {
            clear = true
            clearColor = doubleArrayOf(0.09, 0.10, 0.14, 1.0)
        }
        ibl = IndirectLight.Builder()
            .irradiance(1, floatArrayOf(1.0f, 1.0f, 1.05f))
            .intensity(35_000f)
            .build(engine)
        modelViewer.scene.indirectLight = ibl
        modelViewer.view.blendMode = View.BlendMode.OPAQUE
        installTouch()
    }

    fun start() = choreographer.postFrameCallback(this)
    fun stop() = choreographer.removeFrameCallback(this)

    fun destroy() {
        stop()
        runCatching { modelViewer.destroyModel() }
        ibl?.let { runCatching { engine.destroyIndirectLight(it) } }
        ibl = null
    }

    override fun doFrame(frameTimeNanos: Long) {
        choreographer.postFrameCallback(this)
        val dt = if (lastFrameNanos == 0L) 0f else (frameTimeNanos - lastFrameNanos) / 1e9f
        lastFrameNanos = frameTimeNanos
        val asset = modelViewer.asset
        val animator = runCatching { modelViewer.animator }.getOrNull()
        val playing = playingAnimation
        if (asset != null && animator != null) {
            if (playing != null && playing < animator.animationCount) {
                val duration = animator.getAnimationDuration(playing)
                animationTime += dt * animationSpeed
                if (animationTime > duration) {
                    if (loopAnimation && duration > 0) animationTime %= duration else { animationTime = duration; playingAnimation = null }
                }
                animator.applyAnimation(playing, animationTime)
                animator.updateBoneMatrices()
                poseDirty = true
            } else if (poseDirty) {
                syncTransforms()
                poseDirty = false
            }
        }
        modelViewer.render(frameTimeNanos)
        onFrame?.invoke()
    }

    /** 重新导出并加载整个场景（结构变化后调用）。 */
    fun load(scene: MScene) {
        this.scene = scene
        val (bytes, _) = GlbExporter.export(
            scene,
            GlbExporter.Options(imageTransform = { AndroidImageCodec.forRendering(it) }, indexNames = true),
        )
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
        runCatching { modelViewer.destroyModel() }
        modelViewer.loadModelGlb(buffer)
        val asset = modelViewer.asset ?: return
        nodeOrder = scene.allNodes()
        entityOf.clear(); nodeOfEntity.clear()
        nodeOrder.forEachIndexed { i, n ->
            val e = asset.getFirstEntityByName("${GlbExporter.INDEX_PREFIX}$i")
            if (e != 0) { entityOf[n] = e; nodeOfEntity[e] = n }
        }
        // 单位立方体：最长边 2，居中
        val b = SceneEval.worldBounds(scene)
        unitTransform = if (b != null) {
            val ext = maxOf(b.size.x, b.size.y, b.size.z).coerceAtLeast(1e-6f)
            Mat4.scale(Vec3(2f / ext)) * Mat4.translation(-b.center)
        } else Mat4()
        val tm = engine.transformManager
        tm.setTransform(tm.getInstance(asset.root), unitTransform.m)
        poseDirty = true
    }

    /** 把 MNode 的局部变换写进 Filament（拖动、骨骼姿态、撤销后）。 */
    fun syncTransforms() {
        val tm = engine.transformManager
        for ((n, e) in entityOf) {
            val inst = tm.getInstance(e)
            if (inst != 0) tm.setTransform(inst, n.localMatrix.m)
        }
        runCatching { modelViewer.animator?.updateBoneMatrices() }
    }

    fun markPoseDirty() { poseDirty = true }

    val animationNames: List<String>
        get() = runCatching { val a = modelViewer.animator!!; (0 until a.animationCount).map { a.getAnimationName(it).ifEmpty { "#${it + 1}" } } }.getOrDefault(emptyList())

    fun animationDuration(i: Int): Float = runCatching { modelViewer.animator!!.getAnimationDuration(i) }.getOrDefault(0f)

    // MARK: 投影（选中框 / 坐标轴 / 骨骼叠加层）

    private val view = DoubleArray(16)
    private val proj = DoubleArray(16)

    /** 模型空间点 → 屏幕像素（看不见返回 null）。 */
    fun project(p: Vec3): Pair<Float, Float>? {
        val cam = modelViewer.camera
        cam.getViewMatrix(view)
        cam.getProjectionMatrix(proj)
        val w = unitTransform.transformPoint(p)
        val v = DoubleArray(4)
        for (r in 0 until 4) v[r] = view[r] * w.x + view[4 + r] * w.y + view[8 + r] * w.z + view[12 + r]
        val c = DoubleArray(4)
        for (r in 0 until 4) c[r] = proj[r] * v[0] + proj[4 + r] * v[1] + proj[8 + r] * v[2] + proj[12 + r] * v[3]
        if (c[3] <= 1e-6) return null
        val ndcX = c[0] / c[3]; val ndcY = c[1] / c[3]
        val vw = surfaceView.width.toFloat(); val vh = surfaceView.height.toFloat()
        return Pair(((ndcX * 0.5 + 0.5) * vw).toFloat(), ((1 - (ndcY * 0.5 + 0.5)) * vh).toFloat())
    }

    /** 相机右方向（模型空间）。 */
    fun cameraRight(): Vec3 {
        val cam = modelViewer.camera
        cam.getViewMatrix(view)
        return Vec3(view[0].toFloat(), view[4].toFloat(), view[8].toFloat()).normalized()
    }

    // MARK: 手势

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var manipulating = false
    private var startTrs: List<SceneDocument.Trs> = emptyList()
    private var startWorld: List<Mat4> = emptyList()

    @SuppressLint("ClickableViewAccessibility")
    private fun installTouch() {
        surfaceView.setOnTouchListener { _, event ->
            val doc = document
            val canManipulate = doc != null && doc.tool != SceneDocument.Tool.view && doc.selection.isNotEmpty()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x; downY = event.y; lastX = event.x; lastY = event.y
                    dragging = false
                    manipulating = canManipulate
                    if (manipulating) {
                        startTrs = doc!!.selection.map { doc.trs(it) }
                        startWorld = doc.selection.map { it.worldMatrix }
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // 双指：交给相机
                    if (manipulating) finishManipulation()
                    manipulating = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (hypot(event.x - downX, event.y - downY) > 12) dragging = true
                    if (manipulating && event.pointerCount == 1) {
                        manipulate(V(event.x - downX, event.y - downY))
                        lastX = event.x; lastY = event.y
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (manipulating) finishManipulation()
                    else if (!dragging) pick(event.x, event.y)
                    manipulating = false
                }
                MotionEvent.ACTION_CANCEL -> { if (manipulating) finishManipulation(); manipulating = false }
            }
            if (!manipulating) modelViewer.onTouchEvent(event)
            true
        }
    }

    private class V(val x: Float, val y: Float)

    private fun manipulate(drag: V) {
        val doc = document ?: return
        val nodes = doc.selection
        val axisIdx = doc.axis.index
        val axes = listOf(Vec3(1f, 0f, 0f), Vec3(0f, 1f, 0f), Vec3(0f, 0f, 1f))
        nodes.forEachIndexed { i, n ->
            val st = startTrs.getOrNull(i) ?: return@forEachIndexed
            val parentInv = (n.parent?.worldMatrix ?: Mat4()).inverse()
            when (doc.tool) {
                SceneDocument.Tool.move -> {
                    val origin = startWorld[i].translation
                    val unit = (SceneEval.worldBounds(n) ?: SceneEval.worldBounds(doc.scene))?.size?.let { maxOf(it.x, it.y, it.z) }?.coerceAtLeast(1e-3f) ?: 1f
                    var delta = Vec3.ZERO
                    val useAxes = if (axisIdx != null) listOf(axes[axisIdx]) else listOf(axes[0], axes[1])
                    for (a in useAxes) {
                        val p0 = project(origin) ?: continue
                        val p1 = project(origin + a * unit) ?: continue
                        delta += Manipulator.axisMove(
                            Manipulator.V2(drag.x, drag.y), Manipulator.V2(p1.first - p0.first, p1.second - p0.second), a, unit,
                        )
                    }
                    val localDelta = parentInv.transformDirection(delta)
                    n.translation = st.t + localDelta
                }
                SceneDocument.Tool.rotate -> {
                    val q = Manipulator.rotation(Manipulator.V2(drag.x, drag.y), axisIdx?.let { axes[it] }, cameraRight())
                    // 世界旋转换算到父空间
                    val pq = (n.parent?.worldMatrix ?: Mat4()).decompose().second
                    n.rotation = (pq.inverse * q * pq * st.r).normalized()
                }
                SceneDocument.Tool.scale -> {
                    n.scale = Manipulator.applyScale(st.s, Manipulator.scaleFactor(Manipulator.V2(drag.x, drag.y)), axisIdx)
                }
                SceneDocument.Tool.view -> Unit
            }
        }
        syncTransforms()
    }

    private fun finishManipulation() {
        val doc = document ?: return
        val name = when (doc.tool) {
            SceneDocument.Tool.move -> "移动 / Move"
            SceneDocument.Tool.rotate -> "旋转 / Rotate"
            SceneDocument.Tool.scale -> "缩放 / Scale"
            else -> "变换 / Transform"
        }
        doc.commitTransforms(doc.selection, startTrs, name)
        onTransformEnd?.invoke()
    }

    private fun pick(x: Float, y: Float) {
        val h = surfaceView.height
        modelViewer.view.pick(x.toInt(), (h - y).toInt(), surfaceView.handler) { result ->
            val node = nodeOfEntity[result.renderable]
            onPick?.invoke(node)
        }
    }

    companion object {
        fun axisColor(a: AxisLock) = when (a) { AxisLock.x -> 0xFFE5484D.toInt(); AxisLock.y -> 0xFF46A758.toInt(); AxisLock.z -> 0xFF3E63DD.toInt(); else -> -1 }
    }
}
