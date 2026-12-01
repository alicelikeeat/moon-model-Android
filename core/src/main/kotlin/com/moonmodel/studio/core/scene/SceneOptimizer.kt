package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Vec3
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.sqrt

/** 可执行的优化动作。Claude 和本地规则都产出这个类型，用户确认后再执行（与 iOS 相同的 7 种）。 */
enum class OptimizationKind(val id: String, val title: String, val titleEn: String, val order: Int) {
    downscaleTextures("downscale_textures", "缩小贴图", "Downscale textures", 3),
    compressTextures("compress_textures", "压缩贴图", "Compress textures", 4),
    mergeDuplicateMaterials("merge_duplicate_materials", "合并重复材质", "Merge duplicate materials", 1),
    removeEmptyNodes("remove_empty_nodes", "清理空节点", "Remove empty nodes", 0),
    decimateStaticMeshes("decimate_static_meshes", "静态网格减面", "Decimate static meshes", 2),
    normalizeScale("normalize_scale", "统一尺寸", "Normalize scale", 5),
    groundAndCenter("ground_and_center", "落地居中", "Ground and center", 6);

    /** value 参数的含义，用于界面展示。 */
    fun describe(value: Double): String = when (this) {
        downscaleTextures -> "最长边 ≤ ${value.toInt()} px / max edge ${value.toInt()} px"
        compressTextures -> "JPEG 质量 ${(value * 100).toInt()}% / quality ${(value * 100).toInt()}%"
        decimateStaticMeshes -> "保留 ${(value * 100).toInt()}% 三角面 / keep ${(value * 100).toInt()}%"
        normalizeScale -> "高度 %.2f m / height %.2f m".format(value, value)
        else -> ""
    }

    val valueRange: ClosedFloatingPointRange<Double>?
        get() = when (this) {
            downscaleTextures -> 256.0..4096.0
            compressTextures -> 0.4..0.95
            decimateStaticMeshes -> 0.05..0.95
            normalizeScale -> 0.05..20.0
            else -> null
        }

    val defaultValue: Double
        get() = when (this) {
            downscaleTextures -> 2048.0; compressTextures -> 0.8; decimateStaticMeshes -> 0.5; normalizeScale -> 1.7
            else -> 0.0
        }

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

data class OptimizationAction(
    val kind: OptimizationKind,
    val value: Double,
    val reason: String,
    val enabled: Boolean = true,
)

/** 贴图编解码（App 用 android.graphics.Bitmap 实现；JVM 测试用 ImageIO）。 */
interface ImageCodec {
    /** 缩小到最长边 ≤ maxEdge；不需要缩小返回 null。返回 (bytes, mimeType)。 */
    fun downscale(image: MImage, maxEdge: Int): Pair<ByteArray, String>?
    /** 不透明贴图压成 JPEG；带 alpha 返回 null。 */
    fun compressJpeg(image: MImage, quality: Double): ByteArray?
}

/** 执行优化（iOS SceneOptimizer 的移植）。返回每一步的结果说明。 */
object SceneOptimizer {
    private fun fmt(n: Int) = NumberFormat.getIntegerInstance(Locale.US).format(n)

    fun apply(actions: List<OptimizationAction>, scene: MScene, codec: ImageCodec?): List<String> =
        actions.filter { it.enabled }.sortedBy { it.kind.order }.map { a ->
            when (a.kind) {
                OptimizationKind.downscaleTextures -> {
                    val n = transformImages(scene) { img -> codec?.downscale(img, a.value.toInt()) }
                    "缩小了 $n 张贴图 / Downscaled $n textures"
                }
                OptimizationKind.compressTextures -> {
                    val n = transformImages(scene) { img -> codec?.compressJpeg(img, a.value)?.let { Pair(it, "image/jpeg") } }
                    "压缩了 $n 张不透明贴图 / Compressed $n opaque textures"
                }
                OptimizationKind.mergeDuplicateMaterials -> { val n = mergeDuplicateMaterials(scene); "合并了 $n 个重复材质 / Merged $n duplicate materials" }
                OptimizationKind.removeEmptyNodes -> { val n = removeEmptyNodes(scene); "删除了 $n 个空节点 / Removed $n empty nodes" }
                OptimizationKind.decimateStaticMeshes -> {
                    val (before, after) = decimateStatic(scene, a.value)
                    "静态网格 ${fmt(before)} → ${fmt(after)} 面 / Static meshes ${fmt(before)} → ${fmt(after)} triangles"
                }
                OptimizationKind.normalizeScale -> normalizeScale(scene, a.value.toFloat())
                OptimizationKind.groundAndCenter -> groundAndCenter(scene)
            }
        }

    fun transformImages(scene: MScene, transform: (MImage) -> Pair<ByteArray, String>?): Int {
        var changed = 0
        for (img in scene.images()) {
            val out = transform(img) ?: continue
            img.replace(out.first, out.second)
            changed += 1
        }
        return changed
    }

    fun mergeDuplicateMaterials(scene: MScene): Int {
        val canonical = HashMap<String, MMaterial>()
        val merged = HashSet<MMaterial>()
        for (node in scene.meshNodes()) {
            for (p in node.mesh!!.primitives) {
                val m = p.material ?: continue
                val existing = canonical.getOrPut(m.signature()) { m }
                if (existing !== m) { merged.add(m); p.material = existing }
            }
        }
        return merged.size
    }

    fun removeEmptyNodes(scene: MScene): Int {
        val bones = HashSet(scene.bones())
        scene.skins().forEach { s -> s.skeleton?.let { bones.add(it) } }
        val animated = SceneAnalyzer.animatedNodes(scene)
        var removed = 0
        while (true) {
            val candidates = scene.allNodes().filter { SceneAnalyzer.isRemovableEmpty(it, bones, animated) }
            if (candidates.isEmpty()) break
            for (c in candidates) {
                val p = c.parent
                if (p != null) p.children.remove(c) else scene.roots.remove(c)
                c.parent = null
            }
            removed += candidates.size
        }
        return removed
    }

    private fun applyToRoots(scene: MScene, m: Mat4) {
        for (r in scene.roots) r.localMatrixValue = m * r.localMatrix
    }

    fun normalizeScale(scene: MScene, targetHeight: Float): String {
        val b = SceneEval.worldBounds(scene)
        if (b == null || b.size.y <= 1e-6f) return "没有可测量的网格 / Nothing to measure"
        val s = targetHeight / b.size.y
        val pivot = Vec3(b.center.x, b.min.y, b.center.z)
        // 以底部中心为基准缩放，模型不会跑位
        applyToRoots(scene, Mat4.translation(pivot) * Mat4.scale(Vec3(s)) * Mat4.translation(-pivot))
        return "缩放 ×%.3f，高度 %.2f m / Scaled ×%.3f to %.2f m".format(s, targetHeight, s, targetHeight)
    }

    fun groundAndCenter(scene: MScene): String {
        val b = SceneEval.worldBounds(scene) ?: return "没有可测量的网格 / Nothing to measure"
        val offset = Vec3(-b.center.x, -b.min.y, -b.center.z)
        applyToRoots(scene, Mat4.translation(offset))
        return "平移 (%.2f, %.2f, %.2f) / Moved by (%.2f, %.2f, %.2f)".format(offset.x, offset.y, offset.z, offset.x, offset.y, offset.z)
    }

    /** 只处理没有蒙皮/变形的网格，骨骼动画不受影响。 */
    fun decimateStatic(scene: MScene, ratio: Double): Pair<Int, Int> {
        val replaced = HashMap<MMesh, MMesh>()
        var before = 0
        var after = 0
        for (node in scene.meshNodes()) {
            val mesh = node.mesh!!
            if (node.skin != null || mesh.primitives.any { it.morphTargets.isNotEmpty() }) continue
            replaced[mesh]?.let { node.mesh = it; continue }
            val original = mesh.triangleCount
            before += original
            val simplified = MeshDecimator.decimate(mesh, ratio)
            if (simplified != null) {
                replaced[mesh] = simplified
                node.mesh = simplified
                after += simplified.triangleCount
            } else {
                after += original
            }
        }
        return Pair(before, after)
    }
}

/** 顶点聚类减面：快、稳，适合道具和场景类静态网格（iOS MeshDecimator 的移植）。 */
object MeshDecimator {
    fun decimate(mesh: MMesh, ratio: Double): MMesh? {
        // 同一个网格的子网格共用顶点时按整体聚类（与 SceneKit 的一个 geometry 多个 element 相同）
        val groups = mesh.primitives.groupBy { System.identityHashCode(it.positions) }
        val out = MMesh(mesh.name)
        var changed = false
        for (prims in groups.values) {
            val result = decimate(prims, ratio)
            if (result != null) { out.primitives.addAll(result); changed = true } else out.primitives.addAll(prims)
        }
        return if (changed) out else null
    }

    private data class Key(val x: Int, val y: Int, val z: Int)

    fun decimate(prims: List<MPrimitive>, ratio: Double): List<MPrimitive>? {
        if (prims.any { it.mode != PrimitiveMode.TRIANGLES }) return null
        val first = prims.first()
        val positions = first.positions
        val count = positions.size / 3
        val normals = first.normals?.takeIf { it.size == positions.size }
        val uvs = first.uv0?.takeIf { it.size == count * 2 }
        val elements = prims.map { it.indices }
        val originalTris = elements.sumOf { it.size / 3 }
        if (originalTris <= 64) return null
        val target = maxOf(32, (originalTris * ratio).toInt())

        var lo = Vec3(Float.MAX_VALUE)
        var hi = Vec3(-Float.MAX_VALUE)
        for (i in 0 until count) {
            val p = first.position(i)
            lo = Vec3.min(lo, p); hi = Vec3.max(hi, p)
        }
        val diag = (hi - lo).length()
        if (diag <= 0) return null

        var resolution = maxOf(8.0, sqrt(target.toDouble()) * 3)
        var bestReps = IntArray(0)
        var bestElements: List<IntArray> = emptyList()
        for (iter in 0 until 16) {
            val cell = diag / resolution.toFloat()
            val cells = HashMap<Key, Int>()
            val remap = IntArray(count)
            val reps = ArrayList<Int>()
            for (i in 0 until count) {
                val q = (first.position(i) - lo) / cell
                val key = Key(q.x.toInt(), q.y.toInt(), q.z.toInt())
                val existing = cells[key]
                if (existing != null) remap[i] = existing else { cells[key] = reps.size; remap[i] = reps.size; reps.add(i) }
            }
            var tris = 0
            val newElements = elements.map { idx ->
                val o = ArrayList<Int>(idx.size)
                var t = 0
                while (t + 2 < idx.size) {
                    val a = remap[idx[t]]; val b = remap[idx[t + 1]]; val c = remap[idx[t + 2]]
                    if (a != b && b != c && a != c) { o += a; o += b; o += c }
                    t += 3
                }
                tris += o.size / 3
                o.toIntArray()
            }
            bestReps = reps.toIntArray()
            bestElements = newElements
            if (tris <= target || resolution < 4) break
            resolution *= 0.8
        }

        val newPositions = FloatArray(bestReps.size * 3) { positions[bestReps[it / 3] * 3 + it % 3] }
        val newNormals = normals?.let { n -> FloatArray(bestReps.size * 3) { n[bestReps[it / 3] * 3 + it % 3] } }
        val newUvs = uvs?.let { u -> FloatArray(bestReps.size * 2) { u[bestReps[it / 2] * 2 + it % 2] } }
        return prims.mapIndexed { i, p ->
            MPrimitive(newPositions, bestElements[i]).also {
                it.normals = newNormals
                it.uv0 = newUvs
                it.material = p.material
            }
        }
    }
}

/** 离线规则引擎：没有 API Key 时也能给出方案（iOS LocalAdvisor 的移植）。 */
object LocalAdvisor {
    data class Plan(val summary: String, val score: Int, val actions: List<OptimizationAction>, val modelUsed: String)

    private fun fmt(n: Int) = NumberFormat.getIntegerInstance(Locale.US).format(n)

    fun plan(r: ModelReport, profile: TargetProfile): Plan {
        val actions = ArrayList<OptimizationAction>()
        if (r.emptyNodes > 0) actions += OptimizationAction(OptimizationKind.removeEmptyNodes, 0.0, "有 ${r.emptyNodes} 个空节点 / ${r.emptyNodes} empty nodes")
        if (r.duplicateMaterials > 0) {
            actions += OptimizationAction(OptimizationKind.mergeDuplicateMaterials, 0.0, "${r.duplicateMaterials} 个重复材质，可减少 Draw Call / fewer draw calls")
        }
        if (r.triangles > profile.triangleBudget && r.staticMeshTriangles > 0) {
            val skinned = r.triangles - r.staticMeshTriangles
            val room = maxOf((profile.triangleBudget - skinned).toDouble(), r.staticMeshTriangles * 0.3)
            val ratio = minOf(0.95, maxOf(0.3, room / r.staticMeshTriangles))
            actions += OptimizationAction(OptimizationKind.decimateStaticMeshes, Math.round(ratio * 100) / 100.0,
                "总面数 ${fmt(r.triangles)} 超出预算 ${fmt(profile.triangleBudget)} / ${fmt(r.triangles)} triangles over budget")
        }
        if (r.oversizedTextures > 0 || r.textureMemoryMB > profile.textureMemoryBudgetMB) {
            val edge = if (r.textureMemoryMB > profile.textureMemoryBudgetMB * 2) profile.textureMax / 2 else profile.textureMax
            actions += OptimizationAction(OptimizationKind.downscaleTextures, edge.toDouble(),
                "最大贴图 ${r.maxTextureSize}px，显存约 ${r.textureMemoryMB} MB / largest ${r.maxTextureSize}px, ~${r.textureMemoryMB} MB")
        }
        if (r.textures > 0 && profile != TargetProfile.desktop) {
            actions += OptimizationAction(OptimizationKind.compressTextures, 0.85, "减小导出文件体积 / smaller export", enabled = false)
        }
        val h = r.heightMeters
        if (h > 0 && (h < 0.01f || h > 100f)) {
            actions += OptimizationAction(OptimizationKind.normalizeScale, 1.7, "当前高度 %.3f m，单位可能有误 / height %.3f m looks off".format(h, h))
        }
        if (h > 0 && kotlin.math.abs(r.minY) > maxOf(0.05f, h * 0.05f)) {
            actions += OptimizationAction(OptimizationKind.groundAndCenter, 0.0, "最低点 y = %.2f m / lowest point y = %.2f m".format(r.minY, r.minY))
        }
        val summary = if (actions.isEmpty()) "模型已满足${profile.title}的预算，不需要优化。 / Already within the ${profile.titleEn} budget."
        else "本地规则找到 ${actions.size} 项可优化内容。接入 Claude 后可以按你的目标定制方案。 / Local rules found ${actions.size} improvements. Add a Claude API key for a plan tailored to your goal."
        return Plan(summary, minOf(100, r.score + actions.size * 6), actions, "本地规则 / Local rules")
    }
}
