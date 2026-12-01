package com.moonmodel.studio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.moonmodel.studio.core.moves.MAJoint
import com.moonmodel.studio.core.moves.MoveEvaluator
import com.moonmodel.studio.core.moves.MoveLibrary
import com.moonmodel.studio.core.moves.MovePresets
import com.moonmodel.studio.core.scene.FileSniffer
import com.moonmodel.studio.core.scene.GlbExporter
import com.moonmodel.studio.core.scene.ModelFormat
import com.moonmodel.studio.core.scene.ModelImporter
import com.moonmodel.studio.core.scene.SceneAnalyzer
import com.moonmodel.studio.core.scene.SceneLoadException
import com.moonmodel.studio.core.scene.SceneLoader
import com.moonmodel.studio.core.scene.TargetProfile
import com.moonmodel.studio.data.AndroidImageCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 在真机 / 模拟器上跑：NDK 编译的 libmoonnative（Draco / meshopt / ufbx）、格式嗅探、导入、导出、招式格式。 */
@RunWith(AndroidJUnit4::class)
class DevicePipelineTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val testCtx = InstrumentationRegistry.getInstrumentation().context

    private fun fixture(name: String, as_: String = name): File {
        val dir = File(ctx.cacheDir, "fixtures-${System.nanoTime()}").also { it.mkdirs() }
        val f = File(dir, as_)
        testCtx.assets.open("fixtures/$name").use { input -> f.outputStream().use { input.copyTo(it) } }
        return f
    }

    private fun analyze(f: File) = SceneAnalyzer.analyze(SceneLoader.load(f), TargetProfile.mobile)

    @Test
    fun tripoStyleGlbVariantsDecodeOnDevice() {
        val ref = analyze(fixture("fox.glb"))
        assertEquals(576, ref.triangles)
        assertEquals(24, ref.bones)
        assertEquals(3, ref.animations)
        for (name in listOf("fox-draco.glb", "fox-meshopt.glb", "fox-webp.glb", "tripo-style-draco-webp.glb")) {
            val r = analyze(fixture(name))
            assertEquals(name, ref.triangles, r.triangles)
            assertEquals(name, ref.bones, r.bones)
            assertEquals(name, ref.animations, r.animations)
            assertTrue(name, r.textures > 0)
            assertEquals(name, ref.heightMeters, r.heightMeters, maxOf(0.01f, ref.heightMeters * 0.02f))
        }
    }

    @Test
    fun webpTexturesConvertForFilament() {
        val scene = SceneLoader.load(fixture("tripo-style-draco-webp.glb"))
        val img = scene.images().first()
        assertEquals("image/webp", img.mimeType)
        val png = AndroidImageCodec.forRendering(img)!!
        assertEquals("image/png", png.mimeType)
        assertEquals(img.size, png.size)
    }

    @Test
    fun fbxZipImportOnDevice() {
        val importer = ModelImporter(File(ctx.cacheDir, "Models-${System.nanoTime()}"))
        val bundle = importer.importFiles(listOf(fixture("samba-fbx.zip"))).single()
        assertEquals(ModelFormat.fbx, bundle.format)
        assertEquals("Samba Dancing/Samba Dancing.fbx", bundle.mainRelativePath)
        val r = analyze(bundle.mainFile)
        assertEquals(55_320, r.triangles)
        assertEquals(2, r.skinnedMeshes)
        assertTrue(r.bones >= 50)
        assertEquals(1, r.animations)
        assertEquals(4, r.maxInfluences)
        assertEquals(1.80f, r.heightMeters, 0.05f)
        assertEquals(0f, r.minY, 0.05f)
    }

    @Test
    fun sniffingIgnoresExtensions() {
        assertEquals(FileSniffer.Kind.zip, FileSniffer.detect(fixture("samba-fbx.zip", "tripo_convert_zip.glb")))
        assertEquals(FileSniffer.Kind.glb, FileSniffer.detect(fixture("fox-draco.glb", "tripo_convert_glb.fbx")))
        assertEquals(FileSniffer.Kind.glb, FileSniffer.detect(fixture("fox-meshopt.glb", "download")))
        val importer = ModelImporter(File(ctx.cacheDir, "Models-${System.nanoTime()}"))
        assertEquals(ModelFormat.glb, importer.importFiles(listOf(fixture("tripo-style-draco-webp.glb", "x.fbx"))).single().format)
        try {
            importer.importFiles(listOf(fixture("no-model.zip")))
            fail("no-model.zip should fail")
        } catch (e: SceneLoadException) {
            assertTrue(e.message!!.contains("没有可识别的模型"))
        }
    }

    @Test
    fun glbExportRoundTripOnDevice() {
        for (name in listOf("tripo-style-draco-webp.glb", "Moon-Seraph.glb")) {
            val scene = SceneLoader.load(fixture(name))
            val before = SceneAnalyzer.analyze(scene, TargetProfile.mobile)
            val out = File(ctx.cacheDir, "export-$name").apply { writeBytes(GlbExporter.export(scene).first) }
            val after = analyze(out)
            assertEquals(name, before.triangles, after.triangles)
            assertEquals(name, before.bones, after.bones)
            assertEquals(name, before.animations, after.animations)
        }
    }

    @Test
    fun addAnimationFromAnotherFileOnDevice() {
        val doc = com.moonmodel.studio.core.edit.SceneDocument(SceneLoader.load(fixture("fox.glb")))
        val r = doc.addAnimations(SceneLoader.load(fixture("fox-meshopt.glb"), requireMesh = false))
        assertEquals(3, r.added.size)
        assertEquals(6, doc.report.animations)
        val out = File(ctx.cacheDir, "merged.glb").apply { writeBytes(GlbExporter.export(doc.scene).first) }
        assertEquals(6, analyze(out).animations)
    }

    @Test
    fun moonmoveRoundTripAndAnimatorOnDevice() {
        assertEquals(83, MovePresets.moves.size)
        for (m in MovePresets.moves) assertEquals(m.id, m.toFile(), MoveLibrary.parse(m.jsonBytes()).single().toFile())
        val jab = MovePresets.move("jab")!!
        val s = MoveEvaluator(jab).sample(jab.impact)
        val arm = s.pose.getValue(MAJoint.shoulderL).x
        assertTrue(arm <= -1.6f && arm > -1.85f)
    }
}
