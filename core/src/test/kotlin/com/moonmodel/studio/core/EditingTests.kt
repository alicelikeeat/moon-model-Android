package com.moonmodel.studio.core

import com.moonmodel.studio.core.edit.EditHistory
import com.moonmodel.studio.core.edit.Manipulator
import com.moonmodel.studio.core.edit.Manipulator.V2
import com.moonmodel.studio.core.edit.SceneDocument
import com.moonmodel.studio.core.math.PI_F
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.scene.OptimizationAction
import com.moonmodel.studio.core.scene.OptimizationKind
import com.moonmodel.studio.core.scene.SceneLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 撤销栈、手指变换数学、文档级撤销（对应 iOS EditingTests.swift）。 */
class EditingTests {
    @Test
    fun historyUndoRedoAndCoalescing() {
        val history = EditHistory(coalesceMillis = 800)
        var value = 0
        val t0 = 1_000_000L
        // 连续拖动同一个滑杆 → 合并为一步
        listOf(1, 2, 3).forEachIndexed { i, v ->
            val old = value
            value = v
            history.record("滑杆", "slider", t0 + i * 100L, undo = { value = old }, redo = { value = v })
        }
        assertEquals(1, history.undoStack.size)
        // 另一个控件 → 新的一步
        val old = value
        value = 10
        history.record("开关", "toggle", t0 + 500, undo = { value = old }, redo = { value = 10 })
        assertEquals(2, history.undoStack.size)

        history.undo(); assertEquals(3, value)
        history.undo(); assertEquals(0, value)
        assertFalse(history.canUndo)
        history.redo(); assertEquals(3, value)
        history.redo(); assertEquals(10, value)
        history.undo(); assertEquals(3, value)
        // 新修改清空重做栈
        history.record("新", undo = {}, redo = {})
        assertFalse(history.canRedo)
    }

    @Test
    fun manipulatorMath() {
        // X 轴在屏幕上朝右 100pt / 单位，手指右移 50pt → 沿 X 移动半个单位
        val move = Manipulator.axisMove(V2(50f, 30f), V2(100f, 0f), Vec3(1f, 0f, 0f), 2f)
        assertEquals(1f, move.x, 1e-5f)
        assertEquals(0f, move.y)
        // 轴正对屏幕：不移动
        assertEquals(Vec3.ZERO, Manipulator.axisMove(V2(50f, 0f), V2(0f, 0f), Vec3(0f, 0f, 1f), 1f))
        // 上拖 150pt 放大一倍，下拖缩小一半
        assertEquals(2f, Manipulator.scaleFactor(V2(0f, -150f)), 1e-4f)
        assertEquals(0.5f, Manipulator.scaleFactor(V2(0f, 150f)), 1e-4f)
        assertEquals(Vec3(1f, 4f, 3f), Manipulator.applyScale(Vec3(1f, 2f, 3f), 2f, 1))
        // 锁 Y 轴横拖 → 绕 Y 旋转
        val q = Manipulator.rotation(V2(157.08f, 40f), Vec3(0f, 1f, 0f), Vec3(1f, 0f, 0f))
        assertEquals(PI_F / 2, q.angle, 1e-3f)
        assertEquals(1f, q.axis.dot(Vec3(0f, 1f, 0f)), 1e-4f)
    }

    @Test
    fun documentUndoTransformDeleteAndOptimize() {
        var now = 0L
        val doc = SceneDocument(SceneLoader.load(Fixtures.file("fox.glb")), clock = { now += 2000; now })
        val node = doc.scene.roots.first()

        // 变换 → 撤销 → 重做
        doc.select(node)
        val start = listOf(doc.trs(node))
        node.translation = node.translation + Vec3(1f, 2f, 3f)
        doc.commitTransforms(listOf(node), start, "移动")
        val moved = doc.trs(node)
        assertTrue(doc.history.canUndo)
        doc.undo()
        assertEquals(start[0], doc.trs(node))
        doc.redo()
        assertEquals(moved, doc.trs(node))

        // 删除 → 撤销
        val child = node.children.first()
        doc.delete(listOf(child))
        assertNull(child.parent)
        doc.undo()
        assertSame(node, child.parent)

        // 复制 / 隐藏
        val nodes = doc.scene.allNodes().size
        doc.duplicate(listOf(child))
        assertTrue(doc.scene.allNodes().size > nodes)
        doc.undo()
        assertEquals(nodes, doc.scene.allNodes().size)
        doc.toggleHidden(listOf(child))
        assertTrue(child.hidden)
        doc.undo()
        assertFalse(child.hidden)

        // 优化（快照撤销）
        val before = doc.report.triangles
        doc.apply(listOf(OptimizationAction(OptimizationKind.downscaleTextures, 256.0, "")), JvmImageCodec)
        assertTrue(doc.report.maxTextureSize <= 256)
        doc.undo()
        assertTrue(doc.report.maxTextureSize > 256)
        assertEquals(before, doc.report.triangles)
        assertEquals(24, doc.report.bones)

        // 骨骼姿态
        val bone = doc.bones.first()
        doc.setPoseOffset(bone, Vec3(30f, 0f, 0f))
        assertEquals(30f, doc.poseOffset(bone).x, 0.01f)
        doc.resetPose()
        assertEquals(0f, doc.poseOffset(bone).length(), 0.01f)
    }
}
