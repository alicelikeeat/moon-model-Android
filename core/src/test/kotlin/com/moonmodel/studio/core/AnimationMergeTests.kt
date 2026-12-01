package com.moonmodel.studio.core

import com.moonmodel.studio.core.edit.SceneDocument
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.scene.AnimPath
import com.moonmodel.studio.core.scene.AnimationMerger
import com.moonmodel.studio.core.scene.GlbExporter
import com.moonmodel.studio.core.scene.MChannel
import com.moonmodel.studio.core.scene.ModelImporter
import com.moonmodel.studio.core.scene.SceneAnalyzer
import com.moonmodel.studio.core.scene.SceneLoadException
import com.moonmodel.studio.core.scene.SceneLoader
import com.moonmodel.studio.core.scene.TargetProfile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** 导入动画到模型：按骨骼名对应、单位换算、撤销、导出。 */
class AnimationMergeTests {
    @Test
    fun namesNormalize() {
        assertEquals("hips", AnimationMerger.normalize("mixamorig:Hips"))
        assertEquals("leftarm", AnimationMerger.normalize("Armature|mixamorig1:Left_Arm"))
        assertEquals(AnimationMerger.normalize("b_Spine01_02"), AnimationMerger.normalize("b_spine0102"))
    }

    @Test
    fun foxAnimationsAddedFromAnotherFile() {
        var now = 0L
        val doc = SceneDocument(SceneLoader.load(Fixtures.file("fox.glb")), clock = { now += 2000; now })
        // 来源：Draco 压缩版（同一套骨骼），只要动画
        val source = SceneLoader.load(Fixtures.file("fox-draco.glb"), requireMesh = false)
        val r = doc.addAnimations(source)
        assertEquals(3, r.added.size)
        assertEquals(r.animatedNodes, r.matchedNodes)
        assertEquals(1f, r.translationScale)
        assertEquals(6, doc.report.animations)
        assertTrue(doc.report.animationNames.contains("Survey (2)"))
        // 新动画的通道指向目标模型自己的节点
        val targetNodes = doc.scene.allNodes().toSet()
        assertTrue(r.added.all { a -> a.channels.all { it.node in targetNodes } })

        // 导出 GLB 带上 6 段动画，读回一致
        val out = File(Fixtures.exportDir(), "fox-merged.glb").apply { writeBytes(GlbExporter.export(doc.scene).first) }
        assertEquals(6, SceneAnalyzer.analyze(SceneLoader.load(out), TargetProfile.mobile).animations)

        doc.undo()
        assertEquals(3, doc.report.animations)
        doc.redo()
        assertEquals(6, doc.report.animations)
    }

    @Test
    fun fbxAnimationOntoGlbWithUnitConversion() {
        // 目标：Samba FBX 导出成 GLB 再读回（米）；来源：原 FBX，平移乘 100 模拟厘米单位
        val bundle = ModelImporter(Fixtures.tempDir()).importFiles(listOf(Fixtures.file("samba-fbx.zip"))).single()
        val fbx = SceneLoader.load(bundle.mainFile)
        val glb = File(Fixtures.tempDir(), "samba.glb").apply { writeBytes(GlbExporter.export(fbx, GlbExporter.Options(includeAnimations = false)).first) }
        val target = SceneLoader.load(glb)
        assertEquals(0, target.animations.size)
        val source = SceneLoader.load(bundle.mainFile)
        for (n in source.allNodes()) n.translation = n.translation * 100f
        val anim = source.animations.single()
        val scaled = anim.channels.map { c ->
            if (c.path == AnimPath.TRANSLATION) MChannel(c.node, c.path, c.times, FloatArray(c.values.size) { c.values[it] * 100f }, c.interpolation) else c
        }
        anim.channels.clear(); anim.channels.addAll(scaled)

        val r = AnimationMerger.merge(target, source)
        target.animations.addAll(r.added)
        assertEquals(0.01f, r.translationScale, 1e-4f)
        assertTrue(r.matchedNodes >= 50, "matched ${r.matchedNodes}/${r.animatedNodes}")
        val rep = SceneAnalyzer.analyze(target, TargetProfile.mobile)
        assertEquals(1, rep.animations)
        // 动画第一帧的高度仍约 1.8 m（单位换算正确时不会变成 180 m）
        val rest = com.moonmodel.studio.core.scene.SceneEval.captureRest(target)
        com.moonmodel.studio.core.scene.SceneEval.apply(target.animations.single(), 1f)
        val h = com.moonmodel.studio.core.scene.SceneEval.worldBounds(target)!!.size.y
        com.moonmodel.studio.core.scene.SceneEval.restore(rest)
        assertEquals(1.8f, h, 0.25f)
        assertEquals(Vec3.ZERO.x, 0f)
    }

    @Test
    fun mismatchedSkeletonIsRejected() {
        val target = SceneLoader.load(Fixtures.file("Moon-Seraph.glb"))
        val e = assertFailsWith<SceneLoadException> { AnimationMerger.merge(target, SceneLoader.load(Fixtures.file("fox.glb"))) }
        assertTrue(e.message!!.contains("对不上"))
        val noAnim = SceneLoader.load(Fixtures.file("fox.glb")).also { it.animations.clear() }
        assertFailsWith<SceneLoadException> { AnimationMerger.merge(target, noAnim) }
    }
}
