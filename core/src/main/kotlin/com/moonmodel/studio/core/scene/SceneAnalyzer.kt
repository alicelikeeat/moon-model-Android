package com.moonmodel.studio.core.scene

import kotlinx.serialization.Serializable
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** 优化目标平台，决定预算（与 iOS TargetProfile 相同的数值）。 */
enum class TargetProfile(
    val title: String,
    val titleEn: String,
    val triangleBudget: Int,
    val textureMax: Int,
    val textureMemoryBudgetMB: Double,
    val drawCallBudget: Int,
    val boneBudget: Int,
    val maxInfluences: Int,
) {
    mobile("手机游戏 / 实时", "Mobile game / real-time", 150_000, 2048, 192.0, 60, 120, 4),
    arQuickLook("AR 预览", "AR preview", 100_000, 2048, 128.0, 50, 150, 4),
    desktop("桌面 / 高精度", "Desktop / high detail", 1_000_000, 4096, 1024.0, 300, 512, 8),
}

@Serializable
data class ModelIssue(val severity: String, val title: String, val detail: String)

/** 模型体检结果。也会作为 JSON 发给 Claude 做优化分析（只含统计数据，不含几何）。 */
@Serializable
data class ModelReport(
    var profile: String = TargetProfile.mobile.name,
    var triangles: Int = 0,
    var vertices: Int = 0,
    var meshes: Int = 0,
    var staticMeshTriangles: Int = 0,
    var skinnedMeshes: Int = 0,
    var drawCalls: Int = 0,
    var nodes: Int = 0,
    var emptyNodes: Int = 0,
    var materials: Int = 0,
    var duplicateMaterials: Int = 0,
    var textures: Int = 0,
    var maxTextureSize: Int = 0,
    var oversizedTextures: Int = 0,
    var textureMemoryMB: Double = 0.0,
    var bones: Int = 0,
    var maxInfluences: Int = 0,
    var morphTargets: Int = 0,
    var animations: Int = 0,
    var animationNames: List<String> = emptyList(),
    var sizeMeters: List<Float> = listOf(0f, 0f, 0f),
    var minY: Float = 0f,
    var score: Int = 100,
    var issues: List<ModelIssue> = emptyList(),
) {
    val heightMeters: Float get() = if (sizeMeters.size > 1) sizeMeters[1] else 0f
}

/** 本地体检：面数、贴图、骨骼、动画、Draw Call，并按目标平台打分（iOS SceneAnalyzer 的移植）。 */
object SceneAnalyzer {
    private fun fmt(n: Int) = NumberFormat.getIntegerInstance(Locale.US).format(n)

    fun isRemovableEmpty(n: MNode, bones: Set<MNode>, animated: Set<MNode>): Boolean =
        n.mesh == null && n.children.isEmpty() && !n.hasLightOrCamera && n !in animated && n.skin == null && n !in bones

    fun animatedNodes(scene: MScene): Set<MNode> = scene.animations.flatMap { a -> a.channels.map { it.node } }.toSet()

    fun analyze(scene: MScene, profile: TargetProfile): ModelReport {
        val r = ModelReport(profile = profile.name)
        val nodes = scene.allNodes()
        r.nodes = nodes.size
        val bones = scene.bones().toSet()
        val animated = animatedNodes(scene)
        r.emptyNodes = nodes.count { isRemovableEmpty(it, bones, animated) }

        val seenMesh = HashSet<MMesh>()
        for (node in nodes) {
            val mesh = node.mesh ?: continue
            r.drawCalls += maxOf(1, mesh.primitives.size)
            if (node.skin != null) {
                r.skinnedMeshes += 1
                r.maxInfluences = maxOf(r.maxInfluences, mesh.primitives.maxOfOrNull { it.influences } ?: 0)
            }
            val morphs = mesh.primitives.maxOfOrNull { it.morphTargets.size } ?: 0
            r.morphTargets += morphs
            if (!seenMesh.add(mesh)) continue
            r.meshes += 1
            val tris = mesh.triangleCount
            r.triangles += tris
            if (node.skin == null && morphs == 0) r.staticMeshTriangles += tris
            r.vertices += mesh.vertexCount
        }

        val materials = scene.materials()
        r.materials = materials.size
        r.duplicateMaterials = materials.size - materials.map { it.signature() }.toSet().size
        var memory = 0.0
        for (img in scene.images()) {
            val (w, h) = img.size ?: continue
            r.textures += 1
            val edge = maxOf(w, h)
            r.maxTextureSize = maxOf(r.maxTextureSize, edge)
            if (edge > profile.textureMax) r.oversizedTextures += 1
            memory += w.toDouble() * h * 4 * 1.33 / 1_048_576
        }
        r.textureMemoryMB = (memory * 10).roundToInt() / 10.0

        r.bones = bones.size
        r.animations = scene.animations.size
        r.animationNames = scene.animations.map { it.name }

        SceneEval.worldBounds(scene)?.let { b ->
            r.sizeMeters = listOf(b.size.x, b.size.y, b.size.z).map { (it * 1000).roundToInt() / 1000f }
            r.minY = b.min.y
        }
        score(r, profile)
        return r
    }

    fun triangleCount(scene: MScene): Int = scene.meshNodes().map { it.mesh!! }.distinct().sumOf { it.triangleCount }

    private fun score(r: ModelReport, profile: TargetProfile) {
        var score = 100
        val issues = ArrayList<ModelIssue>()
        if (r.triangles > profile.triangleBudget) {
            val over = r.triangles.toDouble() / profile.triangleBudget
            score -= minOf(30, ((over - 1) * 20).toInt() + 8)
            issues += ModelIssue(
                if (over > 2) "critical" else "warning", "三角面超出预算 / Over triangle budget",
                "${fmt(r.triangles)} 面，${profile.title}预算 ${fmt(profile.triangleBudget)}。静态网格占 ${fmt(r.staticMeshTriangles)} 面，可以减面。 / " +
                    "${fmt(r.triangles)} triangles, budget ${fmt(profile.triangleBudget)}; static meshes hold ${fmt(r.staticMeshTriangles)}.",
            )
        }
        if (r.oversizedTextures > 0) {
            score -= minOf(15, 5 + r.oversizedTextures * 2)
            issues += ModelIssue("warning", "贴图过大 / Oversized textures",
                "${r.oversizedTextures} 张贴图超过 ${profile.textureMax}px（最大 ${r.maxTextureSize}px）。 / ${r.oversizedTextures} textures exceed ${profile.textureMax}px (max ${r.maxTextureSize}px).")
        }
        if (r.textureMemoryMB > profile.textureMemoryBudgetMB) {
            score -= 12
            issues += ModelIssue("critical", "显存占用高 / High texture memory",
                "贴图解压后约 ${r.textureMemoryMB} MB，预算 ${profile.textureMemoryBudgetMB.toInt()} MB。 / About ${r.textureMemoryMB} MB decoded, budget ${profile.textureMemoryBudgetMB.toInt()} MB.")
        }
        if (r.drawCalls > profile.drawCallBudget) {
            score -= 10
            issues += ModelIssue("warning", "Draw Call 过多 / Too many draw calls",
                "${r.drawCalls} 次绘制，预算 ${profile.drawCallBudget}。合并重复材质可以减少。 / ${r.drawCalls} draws, budget ${profile.drawCallBudget}.")
        }
        if (r.duplicateMaterials > 0) {
            score -= 5
            issues += ModelIssue("info", "重复材质 / Duplicate materials",
                "${r.duplicateMaterials} 个材质与其他材质完全相同，可以合并。 / ${r.duplicateMaterials} materials are identical to others.")
        }
        if (r.emptyNodes > 0) {
            score -= 3
            issues += ModelIssue("info", "空节点 / Empty nodes",
                "${r.emptyNodes} 个节点没有网格、灯光、相机或动画，可以清理。 / ${r.emptyNodes} nodes have no mesh, light, camera or animation.")
        }
        if (r.bones > profile.boneBudget) {
            score -= 10
            issues += ModelIssue("warning", "骨骼数量多 / Many bones", "${r.bones} 根骨骼，建议 ${profile.boneBudget} 以内。 / ${r.bones} bones; keep under ${profile.boneBudget}.")
        }
        if (r.maxInfluences > profile.maxInfluences) {
            score -= 8
            issues += ModelIssue("warning", "单顶点骨骼影响数过多 / Too many influences",
                "每个顶点最多受 ${r.maxInfluences} 根骨骼影响，移动端 GPU 蒙皮建议 ≤ ${profile.maxInfluences}。 / Up to ${r.maxInfluences} bones per vertex; mobile GPUs prefer ≤ ${profile.maxInfluences}.")
        }
        val h = r.heightMeters
        if (h > 0 && (h < 0.01f || h > 100f)) {
            score -= 5
            issues += ModelIssue("warning", "尺寸单位可疑 / Suspicious scale",
                "模型高 %.3f m，可能是单位换算错误（cm/m）。 / The model is %.3f m tall; maybe a cm/m mix-up.".format(h, h))
        }
        if (abs(r.minY) > maxOf(0.05f, h * 0.05f) && h > 0) {
            issues += ModelIssue("info", "未落地 / Not grounded",
                "最低点 y = %.3f m，AR 摆放时会悬空或陷入地面。 / Lowest point y = %.3f m; it will float or sink in AR.".format(r.minY, r.minY))
        }
        if (issues.isEmpty()) {
            issues += ModelIssue("info", "状态良好 / Looks good", "各项指标都在${profile.title}预算内。 / Everything is within the ${profile.titleEn} budget.")
        }
        r.score = score.coerceIn(0, 100)
        r.issues = issues
    }
}
