package com.moonmodel.studio.core

import com.moonmodel.studio.core.ai.ClaudeService
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.scene.FileSniffer
import com.moonmodel.studio.core.scene.GlbExporter
import com.moonmodel.studio.core.scene.GltfLoader
import com.moonmodel.studio.core.scene.LocalAdvisor
import com.moonmodel.studio.core.scene.MMesh
import com.moonmodel.studio.core.scene.MPrimitive
import com.moonmodel.studio.core.scene.MScene
import com.moonmodel.studio.core.scene.MeshDecimator
import com.moonmodel.studio.core.scene.ModelFormat
import com.moonmodel.studio.core.scene.ModelImporter
import com.moonmodel.studio.core.scene.ModelReport
import com.moonmodel.studio.core.scene.OptimizationAction
import com.moonmodel.studio.core.scene.OptimizationKind
import com.moonmodel.studio.core.scene.SceneAnalyzer
import com.moonmodel.studio.core.scene.SceneLoadException
import com.moonmodel.studio.core.scene.SceneLoader
import com.moonmodel.studio.core.scene.SceneOptimizer
import com.moonmodel.studio.core.scene.SimpleFormats
import com.moonmodel.studio.core.scene.TargetProfile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 格式嗅探、Tripo 风格 GLB（Draco / Meshopt / WebP）、FBX ZIP、体检、优化、GLB 导出（对应 iOS FormatTests / PipelineTests / EditingTests）。 */
class ModelPipelineTests {
    private fun analyze(f: File) = SceneAnalyzer.analyze(SceneLoader.load(f), TargetProfile.mobile)

    @Test
    fun tripoStyleGlbVariants() {
        val ref = analyze(Fixtures.file("fox.glb"))
        println("FORMAT fox.glb tris ${ref.triangles} bones ${ref.bones} anims ${ref.animationNames} textures ${ref.textures} height ${ref.heightMeters}")
        assertTrue(ref.bones > 0)
        assertEquals(3, ref.animations)
        for (name in listOf("fox-draco.glb", "fox-meshopt.glb", "fox-webp.glb", "tripo-style-draco-webp.glb")) {
            val r = analyze(Fixtures.file(name))
            println("FORMAT $name tris ${r.triangles} bones ${r.bones} anims ${r.animations} textures ${r.textures} height ${r.heightMeters}")
            assertEquals(ref.triangles, r.triangles, name)
            assertEquals(ref.bones, r.bones, name)
            assertEquals(ref.animations, r.animations, name)
            assertTrue(r.textures > 0, "$name 贴图丢失")
            assertEquals(ref.heightMeters, r.heightMeters, maxOf(0.01f, ref.heightMeters * 0.02f), name)
            val cov = com.moonmodel.studio.core.scene.Thumbnailer.coverage(com.moonmodel.studio.core.scene.Thumbnailer.render(SceneLoader.load(Fixtures.file(name)), 96, 96))
            println("FORMAT $name thumbnail coverage $cov")
            assertTrue(cov > 0.03, "$name 缩略图里看不到模型")
        }
    }

    @Test
    fun fbxZipImport() {
        val importer = ModelImporter(Fixtures.tempDir())
        val bundles = importer.importFiles(listOf(Fixtures.file("samba-fbx.zip")))
        assertEquals(1, bundles.size)
        val bundle = bundles.first()
        assertEquals(ModelFormat.fbx, bundle.format)
        assertEquals("Samba Dancing/Samba Dancing.fbx", bundle.mainRelativePath)

        val scene = SceneLoader.load(bundle.mainFile)
        val r = SceneAnalyzer.analyze(scene, TargetProfile.mobile)
        println("FORMAT samba.fbx tris ${r.triangles} verts ${r.vertices} bones ${r.bones} skinned ${r.skinnedMeshes} anims ${r.animationNames} size ${r.sizeMeters} minY ${r.minY}")
        assertEquals(55_320, r.triangles)
        assertEquals(2, r.skinnedMeshes)
        assertTrue(r.bones >= 50)
        assertEquals(1, r.animations)
        assertEquals(4, r.maxInfluences)
        // 蒙皮后的世界尺寸：约 1.8 m 高，脚在地面
        assertEquals(1.80f, r.heightMeters, 0.05f)
        assertEquals(0f, r.minY, 0.05f)
        assertEquals(18.2f, scene.animations.first().duration, 0.2f)
    }

    @Test
    fun zipWithoutModelExplains() {
        val e = assertFailsWith<SceneLoadException> { ModelImporter(Fixtures.tempDir()).importFiles(listOf(Fixtures.file("no-model.zip"))) }
        assertTrue(e.message!!.contains("没有可识别的模型"), e.message)
    }

    /** Tripo 下载的文件扩展名可能与内容不符：按内容识别。 */
    @Test
    fun mislabeledFilesAreDetectedByContent() {
        val dir = Fixtures.tempDir()
        val importer = ModelImporter(File(dir, "Models"))

        // ZIP 被命名成 .glb
        val fakeGlb = File(dir, "tripo_convert_zip.glb")
        Fixtures.file("samba-fbx.zip").copyTo(fakeGlb)
        assertEquals(FileSniffer.Kind.zip, FileSniffer.detect(fakeGlb))
        val zipBundle = importer.importFiles(listOf(fakeGlb)).single()
        assertEquals(ModelFormat.fbx, zipBundle.format)

        // GLB 被命名成 .fbx
        val fakeFbx = File(dir, "tripo_convert_glb.fbx")
        Fixtures.file("tripo-style-draco-webp.glb").copyTo(fakeFbx)
        val glbBundle = importer.importFiles(listOf(fakeFbx)).single()
        assertEquals(ModelFormat.glb, glbBundle.format)
        assertEquals("glb", glbBundle.mainFile.extension)
        assertEquals(24, analyze(glbBundle.mainFile).bones)

        // 没有扩展名的 GLB
        val noExt = File(dir, "download")
        Fixtures.file("fox-meshopt.glb").copyTo(noExt)
        assertEquals(ModelFormat.glb, importer.importFiles(listOf(noExt)).single().format)

        // 下载失败得到的网页
        val html = File(dir, "expired.glb").apply { writeText("<!DOCTYPE html><html><body>Link expired</body></html>") }
        assertTrue(assertFailsWith<SceneLoadException> { importer.importFiles(listOf(html)) }.message!!.contains("网页"))

        // 空文件
        val empty = File(dir, "empty.glb").apply { writeBytes(ByteArray(0)) }
        assertTrue(assertFailsWith<SceneLoadException> { importer.importFiles(listOf(empty)) }.message!!.contains("空文件"))

        // JSON 错误信息
        assertEquals(FileSniffer.Kind.html, FileSniffer.detect("""{"error":"expired","code":403}""".toByteArray()))
        assertEquals(FileSniffer.Kind.gltf, FileSniffer.detect("""{"asset":{"version":"2.0"}}""".toByteArray()))
        assertEquals(FileSniffer.Kind.fbx, FileSniffer.detect("; FBX 7.4.0 project file".toByteArray()))
        assertEquals(FileSniffer.Kind.ply, FileSniffer.detect("ply\nformat ascii 1.0".toByteArray()))
        assertEquals(FileSniffer.Kind.obj, FileSniffer.detect("# obj\nv 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3\n".toByteArray()))
        assertEquals(FileSniffer.Kind.stl, FileSniffer.detect("solid x\n facet normal 0 0 1\n".toByteArray()))
    }

    @Test
    fun seraphSkeletonAndAnimation() {
        val scene = SceneLoader.load(Fixtures.file("Moon-Seraph.glb"))
        val report = SceneAnalyzer.analyze(scene, TargetProfile.mobile)
        assertTrue(report.triangles > 0)
        assertTrue(report.materials > 0)
        assertTrue(report.textures > 0)
        assertEquals(30, report.bones)
        assertTrue(report.skinnedMeshes > 0)
        assertTrue(report.animationNames.contains("Wings_Fold_Spread"), "${report.animationNames}")
        println("Seraph report: ${report.triangles} tris, ${report.bones} bones, score ${report.score}")
    }

    @Test
    fun optimizeKeepsSkeleton() {
        val scene = SceneLoader.load(Fixtures.file("Moon-Seraph.glb"))
        val before = SceneAnalyzer.analyze(scene, TargetProfile.arQuickLook)
        val log = SceneOptimizer.apply(
            listOf(
                OptimizationAction(OptimizationKind.removeEmptyNodes, 0.0, ""),
                OptimizationAction(OptimizationKind.mergeDuplicateMaterials, 0.0, ""),
                OptimizationAction(OptimizationKind.downscaleTextures, 512.0, ""),
                OptimizationAction(OptimizationKind.decimateStaticMeshes, 0.5, ""),
                OptimizationAction(OptimizationKind.groundAndCenter, 0.0, ""),
            ),
            scene, JvmImageCodec,
        )
        assertEquals(5, log.size)
        val after = SceneAnalyzer.analyze(scene, TargetProfile.arQuickLook)
        assertEquals(before.bones, after.bones)
        assertEquals(before.animations, after.animations)
        assertTrue(after.maxTextureSize <= 512, "max ${after.maxTextureSize}")
        assertTrue(after.triangles <= before.triangles)
        assertEquals(0f, after.minY, 0.01f)
    }

    private fun sphere(segments: Int): MMesh {
        val pos = ArrayList<Float>(); val idx = ArrayList<Int>()
        val rings = segments / 2
        for (r in 0..rings) for (s in 0..segments) {
            val th = Math.PI * r / rings; val ph = 2 * Math.PI * s / segments
            pos += (sin(th) * cos(ph)).toFloat(); pos += cos(th).toFloat(); pos += (sin(th) * sin(ph)).toFloat()
        }
        for (r in 0 until rings) for (s in 0 until segments) {
            val a = r * (segments + 1) + s; val b = a + segments + 1
            idx += a; idx += b; idx += a + 1; idx += a + 1; idx += b; idx += b + 1
        }
        val p = pos.toFloatArray()
        return MMesh("sphere").also { it.primitives.add(MPrimitive(p, idx.toIntArray()).also { pr -> pr.normals = p.copyOf() }) }
    }

    @Test
    fun decimatorReducesTriangles() {
        val mesh = sphere(96)
        val tris = mesh.triangleCount
        val simplified = assertNotNull(MeshDecimator.decimate(mesh, 0.25))
        val after = simplified.triangleCount
        assertTrue(after <= tris / 4 + 1, "$tris → $after")
        assertTrue(after > 0)
    }

    @Test
    fun gltfRejectsKtx2() {
        GltfLoader.checkSupported(GltfLoader.split(Fixtures.file("Moon-Seraph.glb").readBytes()).first)
        val json = """{"asset":{"version":"2.0"},"extensionsRequired":["KHR_texture_basisu"]}""".toByteArray().let { j -> j.copyOf(j.size + (4 - j.size % 4) % 4).also { for (i in j.size until it.size) it[i] = 0x20 } }
        val glb = ByteBuffer.allocate(20 + json.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x46546C67).putInt(2).putInt(20 + json.size).putInt(json.size).putInt(0x4E4F534A).put(json).array()
        val e = assertFailsWith<SceneLoadException> { GltfLoader.load(glb) }
        assertTrue(e.message!!.contains("KTX2"), e.message)
    }

    @Test
    fun simpleFormats() {
        val obj = SimpleFormats.loadObj("v 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nvt 0 0\nvt 1 0\nvt 1 1\nvt 0 1\nf 1/1 2/2 3/3 4/4\n", "quad") { null }
        assertEquals(2, SceneAnalyzer.triangleCount(obj))
        val stl = StringBuilder("solid t\n")
        repeat(3) { stl.append(" facet normal 0 0 1\n  outer loop\n   vertex 0 0 0\n   vertex 1 0 0\n   vertex 0 1 $it\n  endloop\n endfacet\n") }
        assertEquals(3, SceneAnalyzer.triangleCount(SimpleFormats.loadStl(stl.toString().toByteArray(), "t")))
        val ply = "ply\nformat ascii 1.0\nelement vertex 4\nproperty float x\nproperty float y\nproperty float z\nelement face 1\nproperty list uchar int vertex_indices\nend_header\n0 0 0\n1 0 0\n1 1 0\n0 1 0\n4 0 1 2 3\n"
        assertEquals(2, SceneAnalyzer.triangleCount(SimpleFormats.loadPly(ply.toByteArray(), "p")))
    }

    @Test
    fun localAdvisorRespectsBudget() {
        val r = ModelReport(triangles = 400_000, staticMeshTriangles = 300_000, maxTextureSize = 8192, oversizedTextures = 3, textures = 3, emptyNodes = 2)
        val kinds = LocalAdvisor.plan(r, TargetProfile.mobile).actions.map { it.kind }.toSet()
        assertTrue(OptimizationKind.decimateStaticMeshes in kinds)
        assertTrue(OptimizationKind.downscaleTextures in kinds)
        assertTrue(OptimizationKind.removeEmptyNodes in kinds)
    }

    @Test
    fun claudeRequestAndResponse() {
        val params = ClaudeService.buildParams(ModelReport(triangles = 1000), TargetProfile.mobile, "", ClaudeService.DEFAULT_MODEL)
        assertEquals("claude-opus-5-5", params.model().asString())
        assertTrue(params.system().isPresent)
        val plan = ClaudeService.parsePlan(
            """{"summary":"ok","score":90,"actions":[{"type":"decimate_static_meshes","value":0.01,"reason":"r"},{"type":"bogus","value":1,"reason":"x"}]}""",
            "claude-opus-5-5",
        )
        assertEquals(1, plan.actions.size)
        assertEquals(0.05, plan.actions[0].value, 1e-9, "数值夹到有效范围")
    }

    // MARK: - GLB 导出往返

    private fun roundTrip(scene: MScene, name: String): Triple<ModelReport, ModelReport, JsonObject> {
        val before = SceneAnalyzer.analyze(scene, TargetProfile.mobile)
        val (bytes, summary) = GlbExporter.export(scene)
        val file = File(Fixtures.exportDir(), "$name.glb").apply { writeBytes(bytes) }
        println("GLBEXPORT $name size ${bytes.size} $summary")
        val json = GltfLoader.split(bytes).first
        // 动画时间戳必须从 0 开始并严格递增
        val accessors = json["accessors"]?.jsonArray
        json["animations"]?.jsonArray?.forEach { a ->
            a.jsonObject["samplers"]!!.jsonArray.forEach { s ->
                val acc = accessors!![s.jsonObject["input"]!!.jsonPrimitive.int].jsonObject
                assertEquals(0.0, acc["min"]!!.jsonArray[0].jsonPrimitive.double, 1e-6)
                assertTrue(acc["max"]!!.jsonArray[0].jsonPrimitive.double > 0)
            }
        }
        val after = SceneAnalyzer.analyze(SceneLoader.load(file), TargetProfile.mobile)
        println("GLBEXPORT $name before tris ${before.triangles} bones ${before.bones} anims ${before.animations} tex ${before.textures} h ${before.heightMeters}")
        println("GLBEXPORT $name after  tris ${after.triangles} bones ${after.bones} anims ${after.animations} tex ${after.textures} h ${after.heightMeters}")
        assertEquals(before.triangles, after.triangles, name)
        assertEquals(before.bones, after.bones, name)
        assertEquals(before.animations, after.animations, name)
        assertEquals(before.textures > 0, after.textures > 0, name)
        assertEquals(before.heightMeters, after.heightMeters, maxOf(0.01f, before.heightMeters * 0.02f), name)
        return Triple(before, after, json)
    }

    @Test
    fun glbExportFoxRoundTrip() {
        val (_, _, json) = roundTrip(SceneLoader.load(Fixtures.file("tripo-style-draco-webp.glb")), "fox")
        val animations = json["animations"]!!.jsonArray
        assertEquals(3, animations.size)
        for (a in animations) assertTrue(a.jsonObject["channels"]!!.jsonArray.size > 5)
        assertEquals(1, (json["skins"] as JsonArray).size)
        roundTrip(SceneLoader.load(Fixtures.file("fox.glb")), "fox-png")
    }

    @Test
    fun glbExportFbxRoundTrip() {
        val bundle = ModelImporter(Fixtures.tempDir()).importFiles(listOf(Fixtures.file("samba-fbx.zip"))).single()
        val (_, after, json) = roundTrip(SceneLoader.load(bundle.mainFile), "samba")
        assertEquals(1.8f, after.heightMeters, 0.05f)
        val animations = json["animations"]!!.jsonArray
        assertEquals(1, animations.size)
        assertTrue(animations[0].jsonObject["channels"]!!.jsonArray.size > 40)
    }

    @Test
    fun glbExportSeraphRoundTrip() {
        val scene = SceneLoader.load(Fixtures.file("Moon-Seraph.glb"))
        // 编辑后再导出：移动根节点
        scene.roots.first().translation = scene.roots.first().translation + Vec3(0f, 0f, 0.5f)
        roundTrip(scene, "seraph")
    }

    @Test
    fun glbExportStaticMesh() {
        val scene = MScene().also { s -> s.addRoot(com.moonmodel.studio.core.scene.MNode("ball").also { it.mesh = sphere(32) }) }
        val (_, _, json) = roundTrip(scene, "sphere")
        assertTrue(json["meshes"] is JsonArray)
        assertTrue((json["asset"]!!.jsonObject["version"] as JsonPrimitive).content == "2.0")
    }
}
