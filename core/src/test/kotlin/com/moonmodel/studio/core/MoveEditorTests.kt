package com.moonmodel.studio.core

import com.moonmodel.studio.core.math.PI_F
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.MACategory
import com.moonmodel.studio.core.moves.MAEase
import com.moonmodel.studio.core.moves.MAHitReact
import com.moonmodel.studio.core.moves.MAJoint
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.core.moves.Mannequin
import com.moonmodel.studio.core.moves.MoveAssignment
import com.moonmodel.studio.core.moves.MoveEditorModel
import com.moonmodel.studio.core.moves.MoveEvaluator
import com.moonmodel.studio.core.moves.MoveFileException
import com.moonmodel.studio.core.moves.MoveJson
import com.moonmodel.studio.core.moves.MoveLibrary
import com.moonmodel.studio.core.moves.MovePack
import com.moonmodel.studio.core.moves.MovePresets
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.IEEErem
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 打击动作编辑器：模板、Moon Action 动画器移植、文件格式、编辑操作、人偶（对应 iOS MoveEditorTests.swift）。 */
class MoveEditorTests {
    private fun preset(id: String): MAMove = assertNotNull(MovePresets.move(id), id)

    @Test
    fun presetsMatchMoonActionSource() {
        val pack = assertNotNull(MovePresets.pack, "MoonActionPresets.moonmoves 没有打包")
        assertEquals(83, pack.moves.size)
        assertEquals(pack.moves.size, MovePresets.moves.size, "每个内置招式都必须通过校验")
        val jab = preset("jab")
        assertEquals(0.1, jab.impact)
        assertEquals(0.05, jab.keys[0].t)
        assertEquals(Vec3(0.12f, 0.18f, 0f), jab.keys[0].pose[MAJoint.spine])
        assertEquals(MAEase.snap, jab.keys[1].ease)
        assertEquals(MAHitReact.head, jab.hitReact)
        assertEquals(MAHitReact.spin, preset("roundhouse").hitReact)
        assertEquals(Vec3(-1.95f, 0f, 0f), MovePresets.stance()[MAJoint.elbowR])
    }

    /** 与 Moon Action 的 AnimationTests.testStrikeReachesImpactPoseOnImpactFrame / testStrikeSettlesBackToGuard 相同的断言。 */
    @Test
    fun evaluatorMatchesMoonActionAnimator() {
        val jab = preset("jab")
        val ev = MoveEvaluator(jab)
        val atImpact = ev.sample(jab.impact)
        val arm = atImpact.pose.getValue(MAJoint.shoulderL).x
        assertTrue(arm <= -1.6f, "arm fully extended (or further) at impact: $arm")
        assertTrue(arm > -1.85f, "overshoot stays controlled: $arm")
        assertEquals(0f, atImpact.pose.getValue(MAJoint.elbowL).x, 0.12f)
        assertTrue(atImpact.pose.getValue(MAJoint.elbowL).x <= 0.001f)
        assertEquals(-1.6f, ev.sample(jab.impact + 0.07).pose.getValue(MAJoint.shoulderL).x, 0.1f, "settles back")

        val cross = preset("cross")
        val end = MoveEvaluator(cross).sample(cross.duration + cross.blendOut + 0.4)
        for (j in listOf(MAJoint.shoulderR, MAJoint.elbowR, MAJoint.shoulderL)) {
            assertEquals(MoveEvaluator.defaultStance.getValue(j).x, end.pose.getValue(j).x, 0.12f, "$j back in guard")
        }

        val spin = preset("spinKick")
        val after = MoveEvaluator(spin).sample(spin.duration + spin.blendOut + 0.3)
        assertTrue(abs(after.rot.y.IEEErem(2 * PI_F)) < 0.05f, "spin ends on a whole turn")
    }

    /** 逐帧数值：juice 公式（×1.3 蓄力、×1.18 过冲、+0.07 前冲、收势帧 +0.07 s、blendOut +0.04）。 */
    @Test
    fun juiceNumbersMatchSpec() {
        val jab = preset("jab")
        val base = MoveEvaluator.defaultStance
        val juiced = MoveEvaluator.juice(jab, base)
        val iImpact = jab.keys.indexOfFirst { abs(it.t - jab.impact) < 1e-6 }
        assertEquals(1, iImpact)
        val k0 = jab.keys[0]
        for ((j, v) in k0.pose) {
            val b = base[j] ?: Vec3.ZERO
            val expected = b + (v - b) * 1.3f
            val got = juiced.keys[0].pose.getValue(j)
            if (j != MAJoint.elbowL && j != MAJoint.elbowR && j != MAJoint.kneeL && j != MAJoint.kneeR) {
                assertEquals(expected.clamp(-3.1f, 3.1f), got, "wind-up $j")
            }
        }
        assertEquals((k0.body ?: Vec3.ZERO) + Vec3(0f, -0.035f, -0.04f), juiced.keys[0].body)
        assertEquals((jab.keys[1].body ?: Vec3.ZERO) + Vec3(0f, -0.02f, 0.07f), juiced.keys[1].body)
        assertEquals(jab.blendOut + 0.04, juiced.blendOut, 1e-9)
        // 命中帧不是最后一帧时不追加收势帧
        assertEquals(if (iImpact + 1 == jab.keys.size) jab.keys.size + 1 else jab.keys.size, juiced.keys.size)
        val ev = MoveEvaluator(jab)
        assertEquals(juiced.duration + juiced.blendOut, ev.totalDuration, 1e-9)
        // 在关键帧上采样得到关键帧本身的值
        val s = ev.sample(jab.impact)
        assertEquals(juiced.keys[1].pose.getValue(MAJoint.shoulderL), s.pose.getValue(MAJoint.shoulderL))
        // 缓动函数
        assertEquals(1 - Math.pow(0.5, 4.0).toFloat(), MAEase.snap.f(0.5f), 1e-6f)
        assertEquals(0.5f, MAEase.inOut.f(0.5f), 1e-6f)
        assertEquals(0.75f, MAEase.out.f(0.5f), 1e-6f)
        assertEquals(0.25f, MAEase.inQuad.f(0.5f), 1e-6f)
    }

    @Test
    fun allPresetsEvaluateAndReturnToGuard() {
        for (m in MovePresets.moves) {
            val ev = MoveEvaluator(m)
            for (i in 0..50) {
                val s = ev.sample(ev.totalDuration * i / 50)
                assertTrue(s.pose.values.all { it.isFinite() } && s.body.isFinite() && s.rot.isFinite(), m.id)
            }
            if (!m.hold && !m.loop) {
                val end = ev.sample(ev.totalDuration + 1)
                assertTrue(end.body.length() < 1e-5f, "${m.id} body back to zero")
            }
        }
    }

    @Test
    fun mirrorAndFileRoundTrip() {
        val jab = preset("jab")
        val m = jab.mirrored()
        assertEquals(Vec3(-1.62f, 0f, -0.05f), m.keys[1].pose[MAJoint.shoulderR])
        assertEquals(Vec3(-0.9f, 0f, 0.3f), m.keys[1].pose[MAJoint.shoulderL], "右肩的值镜像到左肩")
        assertEquals(jab, m.mirrored(), "镜像两次回到原样")

        val custom = jab.copy(id = "jabCustom", name = "改良刺拳", hitStop = 0.08, shake = 0.05f)
        val back = MoveLibrary.parse(custom.jsonBytes()).first()
        assertEquals(custom.toFile(), back.toFile())
        assertEquals(0.08, back.hitStop)
        val json = MoveJson.json.parseToJsonElement(custom.jsonString()).jsonObject
        assertEquals("moonaction.move", json["format"]!!.jsonPrimitive.content)
        assertEquals(1, json["version"]!!.jsonPrimitive.int)
        // 与 iOS JSONEncoder 相同的输出风格
        val text = custom.jsonString()
        assertTrue(text.startsWith("{\n  \"blendOut\" : "), text.take(60))
        assertTrue(text.contains("\"impact\" : 0.1,"), text)
    }

    @Test
    fun presetsRoundTripThroughFile() {
        for (m in MovePresets.moves) {
            val back = MoveLibrary.parse(m.jsonBytes()).single()
            assertEquals(m.toFile(), back.toFile(), m.id)
        }
    }

    @Test
    fun parseRejectsInvalidFiles() {
        assertFailsWith<MoveFileException> { MoveLibrary.parse("""{"format":"other"}""".toByteArray()) }
        assertFailsWith<MoveFileException> {
            MoveLibrary.parse("""{"format":"moonaction.move","version":1,"id":"a","name":"A","category":"strike","impact":0.1,"keys":[{"t":0.1,"pose":{"tail":[0,0,0]}}]}""".toByteArray())
        }
        assertFailsWith<MoveFileException> {
            MoveLibrary.parse("""{"format":"moonaction.move","version":2,"id":"a","name":"A","category":"idle","keys":[{"t":0.1}]}""".toByteArray())
        }
        val ok = MoveLibrary.parse("""{"format":"moonaction.move","version":1,"id":"a","name":"A","category":"idle","keys":[{"t":0.1}],"extra":true}""".toByteArray())
        assertEquals(MAEase.out, ok.single().keys[0].ease, "默认缓动 out")
    }

    @Test
    fun validationMatchesMoonActionRules() {
        var m = preset("jab").copy(impact = 0.11)
        assertFailsWith<MoveFileException>("命中帧不在关键帧上") { m.validate() }
        m = m.copy(impact = 0.0)
        assertFailsWith<MoveFileException>("打击招式需要命中帧") { m.validate() }
        m = preset("jab").copy(id = "bad id")
        assertFailsWith<MoveFileException> { m.validate() }
        m = preset("jab").let { it.copy(keys = it.keys.toMutableList().apply { this[1] = this[1].copy(t = 0.01) }) }
        assertFailsWith<MoveFileException>("时间必须递增") { m.validate() }
        MoveEditorModel.blank().validate()
    }

    @Test
    fun editorOperationsAndUndo() {
        var now = 0L
        val model = MoveEditorModel(MoveEditorModel.blank(), clock = { now })
        assertEquals(3, model.move.keys.size)

        model.playhead = 0.09
        model.addKey()
        assertEquals(listOf(0.06, 0.09, 0.12, 0.2), model.move.keys.map { it.t })
        assertEquals(1, model.selectedKey)

        // 拖动关键帧不能越过相邻帧；命中帧跟着关键帧走
        model.moveKey(2, 0.5)
        assertEquals(0.19, model.move.keys[2].t, 1e-9)
        assertEquals(0.19, model.move.impact, 1e-9)

        // 连续调整同一关节合并为一步
        now += 2000
        model.selectKey(1)
        model.selectedJoint = MAJoint.shoulderL
        val before = model.move
        for (i in 1..5) { now += 100; model.setJoint(MAJoint.shoulderL, Vec3(-0.2f * i, 0f, 0.3f)) }
        model.undo()
        assertEquals(before, model.move)
        model.redo()
        assertEquals(Vec3(-1.0f, 0f, 0.3f), model.move.keys[1].pose[MAJoint.shoulderL])

        // 肘 / 膝限位
        model.setJoint(MAJoint.elbowL, Vec3(1.0f, 0f, 0f))
        assertEquals(0f, model.move.keys[1].pose[MAJoint.elbowL]?.x)

        model.selectKey(0)
        model.setImpactToSelected()
        assertEquals(0.06, model.move.impact)
        assertEquals(MAEase.snap, model.move.keys[0].ease)
        model.move.validate()

        model.deleteKey()
        assertEquals(0.0, model.move.impact, "删除命中帧后需要重新设置")
        assertFailsWith<MoveFileException> { model.move.validate() }
    }

    @Test
    fun playbackFiresImpactWithHitStop() {
        val model = MoveEditorModel(preset("hook"))
        val reactions = ArrayList<MAHitReact>()
        model.onImpact = { r, _ -> reactions.add(r) }
        model.loopPlayback = false
        model.selectKey(null)
        model.playhead = 0.0
        model.play()
        var frames = 0
        while (model.isPlaying && frames < 2000) { model.tick(1.0 / 120); frames += 1 }
        assertEquals(listOf(MAHitReact.spin), reactions)
        assertTrue(frames / 120.0 > model.totalDuration, "顿帧让总时长变长")
    }

    @Test
    fun mannequinMatchesMoonActionSkeleton() {
        val m = Mannequin()
        m.apply(MoveEvaluator.defaultStance)
        // 站姿：头顶高度约 2.1 m，左拳在 +X 侧
        val head = m.worldPosition(MAJoint.head)
        assertEquals(0.28f + 0.95f + 0.07f + 0.74f, head.y, 0.15f)
        val jab = preset("jab")
        m.apply(MoveEvaluator(jab).sample(jab.impact))
        val fist = m.fistL
        assertTrue(fist.z > 0.45f, "刺拳命中时左拳在身前: $fist")
        assertEquals(1.65f, fist.y, 0.35f, "拳头约在肩高")
    }

    @Test
    fun packExportAssignsFighters() {
        val strike = MoveEditorModel.blank().copy(id = "packStrike")
        val finisher = preset("uppercut").copy(id = "packFinisher", category = MACategory.finisher)
        val text = MoveLibrary.packJson(listOf(strike, finisher), "测试包", listOf("kai"))
        val pack = MoveJson.json.decodeFromString(MovePack.serializer(), text)
        assertEquals("moonaction.moves", pack.format)
        assertEquals(listOf(MoveAssignment(listOf("kai"), listOf("packStrike"), listOf("packFinisher"))), pack.assign)
        assertEquals(2, MoveLibrary.parse(text.toByteArray()).size)
        assertTrue((MoveJson.json.parseToJsonElement(text) as JsonObject).containsKey("assign"))
        assertEquals("测试包.moonmoves", MoveLibrary.packFileName("测试包"))
    }
}
