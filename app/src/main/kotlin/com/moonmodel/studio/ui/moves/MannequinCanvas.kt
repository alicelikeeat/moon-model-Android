package com.moonmodel.studio.ui.moves

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import com.moonmodel.studio.core.edit.Manipulator
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.SceneKitEuler
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.MAJoint
import com.moonmodel.studio.core.moves.Mannequin
import com.moonmodel.studio.core.moves.MoveEditorModel
import kotlin.math.cos
import kotlin.math.sin

/** 透视相机（绕目标点轨道旋转）。 */
class OrbitCamera(var yaw: Float = 0.75f, var pitch: Float = 0.18f, var distance: Float = 4.6f, var target: Vec3 = Vec3(0f, 1.15f, 0.55f)) {
    var width = 1f
    var height = 1f
    private val focal get() = 0.95f * minOf(width, height)

    fun basis(): Triple<Vec3, Vec3, Vec3> {
        val eye = eye()
        val f = (target - eye).normalized()
        val r = f.cross(Vec3(0f, 1f, 0f)).normalized()
        val u = r.cross(f)
        return Triple(r, u, f)
    }

    fun eye() = target + Vec3(sin(yaw) * cos(pitch), sin(pitch), cos(yaw) * cos(pitch)) * distance

    /** 世界点 → (屏幕 x, 屏幕 y, 深度)；在相机后面返回 null。 */
    fun project(p: Vec3): Triple<Float, Float, Float>? {
        val (r, u, f) = basis()
        val d = p - eye()
        val z = d.dot(f)
        if (z < 0.05f) return null
        return Triple(width / 2 + d.dot(r) / z * focal, height / 2 - d.dot(u) / z * focal, z)
    }

    fun pixelSize(worldSize: Float, depth: Float) = worldSize / depth * focal
}

private data class Segment(val a: Vec3, val b: Vec3, val radius: Float, val color: Color)

private fun segments(m: Mannequin, skin: Color, accent: Color): List<Segment> {
    val out = ArrayList<Segment>()
    fun w(j: MAJoint, p: Vec3 = Vec3.ZERO) = m.worldPoint(j, p)
    val hips = m.hipsTransform
    out += Segment(hips.transformPoint(Vec3(-0.12f, -0.02f, 0f)), hips.transformPoint(Vec3(0.12f, -0.02f, 0f)), 0.1f, skin)          // 骨盆
    out += Segment(w(MAJoint.spine, Vec3(0f, 0.14f, 0f)), w(MAJoint.spine, Vec3(0f, 0.56f, 0f)), 0.2f, skin)                         // 躯干
    out += Segment(w(MAJoint.spine, Vec3(-0.17f, 0.5f, 0f)), w(MAJoint.spine, Vec3(0.17f, 0.5f, 0f)), 0.09f, skin)                   // 肩
    out += Segment(w(MAJoint.spine, Vec3(0f, 0.56f, 0f)), w(MAJoint.head), 0.05f, skin)                                               // 颈
    out += Segment(w(MAJoint.head, Vec3(0f, 0.08f, 0f)), w(MAJoint.head, Vec3(0f, 0.17f, 0f)), 0.13f, skin)                          // 头
    out += Segment(w(MAJoint.head, Vec3(-0.06f, 0.14f, 0.12f)), w(MAJoint.head, Vec3(0.06f, 0.14f, 0.12f)), 0.025f, accent)          // 面罩（朝 +Z）
    for ((sh, el) in listOf(MAJoint.shoulderL to MAJoint.elbowL, MAJoint.shoulderR to MAJoint.elbowR)) {
        out += Segment(w(sh), w(el), 0.055f, skin)
        out += Segment(w(el), w(el, Vec3(0f, -0.28f, 0.01f)), 0.045f, skin)
        out += Segment(w(el, Vec3(0f, -0.3f, 0.01f)), w(el, Vec3(0f, -0.33f, 0.01f)), 0.065f, accent)                                  // 拳
    }
    for ((hp, kn) in listOf(MAJoint.hipL to MAJoint.kneeL, MAJoint.hipR to MAJoint.kneeR)) {
        out += Segment(w(hp), w(kn), 0.075f, skin)
        out += Segment(w(kn), w(kn, Vec3(0f, -0.44f, 0f)), 0.06f, skin)
        out += Segment(w(kn, Vec3(0f, -0.47f, -0.05f)), w(kn, Vec3(0f, -0.47f, 0.15f)), 0.045f, skin)                                   // 脚
    }
    return out
}

private fun DrawScope.drawMannequin(cam: OrbitCamera, m: Mannequin, skin: Color, accent: Color, shake: Offset) {
    val segs = segments(m, skin, accent).mapNotNull { s ->
        val a = cam.project(s.a) ?: return@mapNotNull null
        val b = cam.project(s.b) ?: return@mapNotNull null
        Triple(s, a, b)
    }.sortedByDescending { (_, a, b) -> a.third + b.third }
    for ((s, a, b) in segs) {
        val depth = (a.third + b.third) / 2
        val shade = (1.25f - depth / 8f).coerceIn(0.55f, 1f)
        val col = Color(s.color.red * shade, s.color.green * shade, s.color.blue * shade, s.color.alpha)
        drawLine(col, Offset(a.first, a.second) + shake, Offset(b.first, b.second) + shake, cam.pixelSize(s.radius * 2, depth), StrokeCap.Round)
    }
}

/**
 * 人台画布：与 Moon Action 骨架一致的 10 关节人偶（+ 可选靶子）。
 * 点关节球选中，单指拖动摆姿势（可锁轴）；空白处拖动旋转视角。
 */
@Composable
fun MannequinCanvas(
    model: MoveEditorModel,
    mannequin: Mannequin,
    dummy: Mannequin?,
    rev: Int,
    shake: Float,
    modifier: Modifier = Modifier,
    onSelectJoint: (MAJoint?) -> Unit,
) {
    val cam = remember { OrbitCamera() }
    var camRev by remember { mutableFloatStateOf(0f) }
    var dragJoint by remember { mutableFloatStateOf(-1f) }
    val handleColor = Color(0xFF39C5E8)
    val selColor = Color(0xFFFF9F0A)

    Canvas(
        modifier
            .pointerInput(model, mannequin) {
                detectTapGestures { pos ->
                    val hit = MAJoint.entries.mapNotNull { j ->
                        val p = cam.project(mannequin.worldPosition(j)) ?: return@mapNotNull null
                        val d = Offset(p.first, p.second) - pos
                        if (d.getDistance() < 48f) j to d.getDistance() else null
                    }.minByOrNull { it.second }?.first
                    onSelectJoint(hit)
                }
            }
            .pointerInput(model, mannequin) {
                var startEuler = Vec3.ZERO
                var startBody = Vec3.ZERO
                var startRot = Vec3.ZERO
                var total = Offset.Zero
                var joint: MAJoint? = null
                var editing = false
                detectDragGestures(
                    onDragStart = { pos ->
                        total = Offset.Zero
                        val k = model.selectedKey
                        editing = false
                        joint = null
                        if (k != null && !model.isPlaying) {
                            when (model.tool) {
                                MoveEditorModel.PoseTool.joint -> {
                                    val hit = MAJoint.entries.mapNotNull { j ->
                                        val p = cam.project(mannequin.worldPosition(j)) ?: return@mapNotNull null
                                        val d = (Offset(p.first, p.second) - pos).getDistance()
                                        if (d < 64f) j to d else null
                                    }.minByOrNull { it.second }?.first ?: model.selectedJoint?.takeIf {
                                        val p = cam.project(mannequin.worldPosition(it))
                                        p != null && (Offset(p.first, p.second) - pos).getDistance() < 140f
                                    }
                                    if (hit != null) {
                                        joint = hit
                                        onSelectJoint(hit)
                                        startEuler = model.effective(hit, k)
                                        editing = true
                                    }
                                }
                                MoveEditorModel.PoseTool.bodyMove -> { startBody = model.effectiveBody(k); editing = true }
                                MoveEditorModel.PoseTool.bodyTurn -> { startRot = model.effectiveRot(k); editing = true }
                            }
                        }
                        dragJoint = if (editing) 1f else -1f
                    },
                    onDragEnd = { dragJoint = -1f },
                    onDragCancel = { dragJoint = -1f },
                ) { change, delta ->
                    change.consume()
                    total += delta
                    val k = model.selectedKey
                    if (!editing || k == null) {
                        cam.yaw -= delta.x * 0.008f
                        cam.pitch = (cam.pitch + delta.y * 0.006f).coerceIn(-0.6f, 1.2f)
                        camRev += 1f
                        return@detectDragGestures
                    }
                    val axisIdx = model.axis.index
                    when (model.tool) {
                        MoveEditorModel.PoseTool.joint -> {
                            val j = joint ?: return@detectDragGestures
                            val startLocal = SceneKitEuler.toQuat(startEuler)
                            val parentRot = mannequin.parentTransform(j).decompose().second
                            val newLocal = if (axisIdx != null) {
                                val axis = listOf(Vec3(1f, 0f, 0f), Vec3(0f, 1f, 0f), Vec3(0f, 0f, 1f))[axisIdx]
                                startLocal * Quat.axisAngle(total.x * 0.01f, axis)
                            } else {
                                val (right, _, _) = cam.basis()
                                val qWorld = Manipulator.rotation(Manipulator.V2(total.x, total.y), null, right)
                                parentRot.inverse * qWorld * parentRot * startLocal
                            }
                            model.setJoint(j, SceneKitEuler.fromQuat(newLocal), coalesce = "drag$k${j.name}")
                        }
                        MoveEditorModel.PoseTool.bodyMove -> {
                            val (r, u, _) = cam.basis()
                            val s = 0.004f
                            val d = r * (total.x * s) - u * (total.y * s)
                            val body = when (axisIdx) {
                                null -> startBody + d
                                2 -> startBody.with(2, startBody.z - total.y * s)   // 上拖 = 前冲
                                else -> startBody.with(axisIdx, startBody[axisIdx] + d[axisIdx])
                            }
                            model.setBody(body, coalesce = "bodyDrag$k")
                        }
                        MoveEditorModel.PoseTool.bodyTurn -> {
                            val i = axisIdx ?: 1
                            model.setRot(startRot.with(i, startRot[i] + total.x * 0.01f), coalesce = "rotDrag$k")
                        }
                    }
                }
            },
    ) {
        cam.width = size.width
        cam.height = size.height
        if (rev < -1 || camRev < -1 || dragJoint < -2) return@Canvas
        val sh = if (shake > 0) Offset((Math.random().toFloat() - 0.5f) * shake * 400, (Math.random().toFloat() - 0.5f) * shake * 400) else Offset.Zero
        // 地面网格
        for (i in -6..6) {
            val a = cam.project(Vec3(i * 0.5f, 0f, -3f)); val b = cam.project(Vec3(i * 0.5f, 0f, 4f))
            if (a != null && b != null) drawLine(Color.White.copy(alpha = 0.08f), Offset(a.first, a.second) + sh, Offset(b.first, b.second) + sh, 1.5f)
            val c = cam.project(Vec3(-3f, 0f, i * 0.5f + 0.5f)); val d = cam.project(Vec3(3f, 0f, i * 0.5f + 0.5f))
            if (c != null && d != null) drawLine(Color.White.copy(alpha = 0.08f), Offset(c.first, c.second) + sh, Offset(d.first, d.second) + sh, 1.5f)
        }
        dummy?.let { drawMannequin(cam, it, Color(0xFF8C525C), Color(0xFFE5484D), sh) }
        drawMannequin(cam, mannequin, Color(0xFFC7CCDB), Color(0xFFFF9F0A), sh)
        // 关节球
        if (!model.isPlaying) {
            for (j in MAJoint.entries) {
                val p = cam.project(mannequin.worldPosition(j)) ?: continue
                val selected = model.selectedJoint == j
                drawCircle(if (selected) selColor else handleColor.copy(alpha = 0.9f), cam.pixelSize(if (selected) 0.065f else 0.045f, p.third), Offset(p.first, p.second) + sh)
            }
        }
    }
}
