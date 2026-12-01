package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.Vec3

/**
 * 与格式无关的场景（对应 iOS 版里 SceneKit 的 SCNScene）。
 * 所有导入器（glTF / FBX / OBJ / STL / PLY）都产出它；体检、优化、编辑、GLB 导出都作用于它；
 * App 渲染时把它导出成未压缩的 GLB 交给 Filament。
 */
class MScene {
    val roots: MutableList<MNode> = ArrayList()
    val animations: MutableList<MAnimation> = ArrayList()
    var name: String = "Scene"

    fun allNodes(): List<MNode> = ArrayList<MNode>().also { out -> roots.forEach { it.collect(out) } }

    fun addRoot(n: MNode) { n.parent = null; roots.add(n) }

    fun skins(): List<MSkin> = allNodes().mapNotNull { it.skin }.distinct()

    /** 被蒙皮引用的骨骼（与 iOS SceneQuery.bones 相同：所有 skinner.bones 去重）。 */
    fun bones(): List<MNode> {
        val seen = LinkedHashSet<MNode>()
        for (n in allNodes()) n.skin?.joints?.forEach { seen.add(it) }
        return seen.toList()
    }

    fun meshNodes(): List<MNode> = allNodes().filter { it.mesh != null }

    fun materials(): List<MMaterial> {
        val seen = LinkedHashSet<MMaterial>()
        for (n in meshNodes()) n.mesh!!.primitives.forEach { p -> p.material?.let { seen.add(it) } }
        return seen.toList()
    }

    fun images(): List<MImage> {
        val seen = LinkedHashSet<MImage>()
        for (m in materials()) m.textures().forEach { seen.add(it.image) }
        return seen.toList()
    }

    fun indexOf(n: MNode): Int = allNodes().indexOf(n)
}

class MNode(var name: String = "") {
    var parent: MNode? = null
    val children: MutableList<MNode> = ArrayList()
    var translation: Vec3 = Vec3.ZERO
    var rotation: Quat = Quat.IDENTITY
    var scale: Vec3 = Vec3(1f)
    var mesh: MMesh? = null
    var skin: MSkin? = null
    var hidden: Boolean = false
    var isJoint: Boolean = false
    /** 文件里的灯光 / 相机（只用于统计与「空节点」判断）。 */
    var hasLightOrCamera: Boolean = false

    fun addChild(c: MNode) {
        c.parent?.children?.remove(c)
        c.parent = this
        children.add(c)
    }

    fun collect(out: MutableList<MNode>) {
        out.add(this)
        children.forEach { it.collect(out) }
    }

    val localMatrix: Mat4 get() = Mat4.trs(translation, rotation, scale)

    var localMatrixValue: Mat4
        get() = localMatrix
        set(m) {
            val (t, r, s) = m.decompose()
            translation = t; rotation = r; scale = s
        }

    val worldMatrix: Mat4
        get() {
            var m = localMatrix
            var p = parent
            while (p != null) { m = p.localMatrix * m; p = p.parent }
            return m
        }

    fun isAncestorOf(n: MNode): Boolean {
        var p = n.parent
        while (p != null) { if (p === this) return true; p = p.parent }
        return false
    }

    /** 深拷贝子树（网格、材质共享，与 SceneKit clone() 一样）。 */
    fun cloneTree(map: MutableMap<MNode, MNode> = HashMap()): MNode {
        val c = MNode(name)
        c.translation = translation; c.rotation = rotation; c.scale = scale
        c.mesh = mesh; c.skin = skin; c.hidden = hidden; c.isJoint = isJoint; c.hasLightOrCamera = hasLightOrCamera
        map[this] = c
        children.forEach { c.addChild(it.cloneTree(map)) }
        return c
    }

    override fun toString() = "MNode($name)"
}

class MMesh(var name: String = "") {
    val primitives: MutableList<MPrimitive> = ArrayList()
    val triangleCount: Int get() = primitives.sumOf { it.triangleCount }
    val vertexCount: Int get() = primitives.sumOf { it.vertexCount }
}

enum class PrimitiveMode(val gl: Int) {
    POINTS(0), LINES(1), LINE_LOOP(2), LINE_STRIP(3), TRIANGLES(4), TRIANGLE_STRIP(5), TRIANGLE_FAN(6);

    companion object { fun of(gl: Int) = entries.firstOrNull { it.gl == gl } ?: TRIANGLES }
}

/** 一个子网格（一次绘制）。三角形条带 / 扇形在导入时就展开成三角形列表。 */
class MPrimitive(
    var positions: FloatArray,
    var indices: IntArray,
) {
    var normals: FloatArray? = null
    var uv0: FloatArray? = null
    var uv1: FloatArray? = null
    var colors: FloatArray? = null        // RGBA
    var tangents: FloatArray? = null      // xyzw
    var joints: IntArray? = null          // 4 / 顶点（JOINTS_0）
    var weights: FloatArray? = null       // 4 / 顶点（WEIGHTS_0）
    var joints1: IntArray? = null         // JOINTS_1（统计每顶点影响数用）
    var weights1: FloatArray? = null
    var morphTargets: MutableList<MMorphTarget> = ArrayList()
    var material: MMaterial? = null
    var mode: PrimitiveMode = PrimitiveMode.TRIANGLES

    val vertexCount: Int get() = positions.size / 3
    val triangleCount: Int get() = if (mode == PrimitiveMode.TRIANGLES) indices.size / 3 else 0
    val influences: Int get() = (if (joints != null) 4 else 0) + (if (joints1 != null) 4 else 0)

    fun position(i: Int) = Vec3(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2])

    fun copyGeometry(): MPrimitive = MPrimitive(positions.copyOf(), indices.copyOf()).also {
        it.normals = normals?.copyOf(); it.uv0 = uv0?.copyOf(); it.uv1 = uv1?.copyOf(); it.colors = colors?.copyOf()
        it.tangents = tangents?.copyOf(); it.joints = joints?.copyOf(); it.weights = weights?.copyOf()
        it.joints1 = joints1?.copyOf(); it.weights1 = weights1?.copyOf()
        it.morphTargets = morphTargets.toMutableList(); it.material = material; it.mode = mode
    }
}

class MMorphTarget(val positions: FloatArray?, val normals: FloatArray?, val name: String? = null)

enum class AlphaMode { OPAQUE, MASK, BLEND }

class MTextureRef(var image: MImage, var texCoord: Int = 0) {
    var wrapS = 10497
    var wrapT = 10497
    var magFilter: Int? = null
    var minFilter: Int? = null
    var scale: Float = 1f   // normal scale / occlusion strength

    fun copy(): MTextureRef = MTextureRef(image, texCoord).also {
        it.wrapS = wrapS; it.wrapT = wrapT; it.magFilter = magFilter; it.minFilter = minFilter; it.scale = scale
    }
}

class MMaterial(var name: String = "") {
    var baseColor = floatArrayOf(1f, 1f, 1f, 1f)
    var metallic = 1f
    var roughness = 1f
    var emissive = Vec3.ZERO
    var emissiveStrength = 1f
    var baseColorTexture: MTextureRef? = null
    var metallicRoughnessTexture: MTextureRef? = null
    var normalTexture: MTextureRef? = null
    var occlusionTexture: MTextureRef? = null
    var emissiveTexture: MTextureRef? = null
    var alphaMode = AlphaMode.OPAQUE
    var alphaCutoff = 0.5f
    var doubleSided = false
    var unlit = false

    fun textures(): List<MTextureRef> =
        listOfNotNull(baseColorTexture, metallicRoughnessTexture, normalTexture, occlusionTexture, emissiveTexture)

    fun copy(): MMaterial = MMaterial(name).also {
        it.baseColor = baseColor.copyOf(); it.metallic = metallic; it.roughness = roughness; it.emissive = emissive
        it.emissiveStrength = emissiveStrength
        it.baseColorTexture = baseColorTexture?.copy(); it.metallicRoughnessTexture = metallicRoughnessTexture?.copy()
        it.normalTexture = normalTexture?.copy(); it.occlusionTexture = occlusionTexture?.copy(); it.emissiveTexture = emissiveTexture?.copy()
        it.alphaMode = alphaMode; it.alphaCutoff = alphaCutoff; it.doubleSided = doubleSided; it.unlit = unlit
    }

    /** 完全相同的材质签名（合并重复材质用，对应 iOS SceneOptimizer.signature）。 */
    fun signature(): String {
        val parts = ArrayList<String>()
        parts += if (unlit) "unlit" else "pbr"
        parts += "$doubleSided|$alphaMode|$alphaCutoff"
        parts += baseColor.joinToString(",") { "%.4f".format(it) }
        parts += "%.4f/%.4f".format(metallic, roughness)
        parts += "%.4f,%.4f,%.4f/%.3f".format(emissive.x, emissive.y, emissive.z, emissiveStrength)
        for (t in listOf(baseColorTexture, metallicRoughnessTexture, normalTexture, occlusionTexture, emissiveTexture)) {
            parts += if (t == null) "nil" else "img${System.identityHashCode(t.image)}/${t.texCoord}/${t.wrapS}/${t.wrapT}/${t.scale}"
        }
        return parts.joinToString("|")
    }
}

/** 编码后的贴图（PNG / JPEG / WebP），按需解码。 */
class MImage(var bytes: ByteArray, var mimeType: String, var name: String = "") {
    private var cachedSize: Pair<Int, Int>? = null
    private var cachedFor: ByteArray? = null

    /** 像素尺寸（只读文件头，不解码）。 */
    val size: Pair<Int, Int>?
        get() {
            if (cachedFor !== bytes) { cachedSize = ImageInfo.size(bytes); cachedFor = bytes }
            return cachedSize
        }

    fun replace(newBytes: ByteArray, newMime: String) {
        bytes = newBytes
        mimeType = newMime
    }
}

class MSkin(var name: String = "") {
    var joints: MutableList<MNode> = ArrayList()
    /** 每根骨骼 16 个 float，列主序 */
    var inverseBind: FloatArray = FloatArray(0)
    var skeleton: MNode? = null

    fun ibm(i: Int): Mat4 = if (inverseBind.size >= (i + 1) * 16) Mat4(inverseBind.copyOfRange(i * 16, i * 16 + 16)) else Mat4()
}

enum class AnimPath(val gltf: String) {
    TRANSLATION("translation"), ROTATION("rotation"), SCALE("scale"), WEIGHTS("weights");

    companion object { fun of(s: String) = entries.firstOrNull { it.gltf == s } }
}

enum class Interpolation { LINEAR, STEP, CUBICSPLINE }

class MChannel(
    val node: MNode,
    val path: AnimPath,
    val times: FloatArray,
    /** 每个关键帧的值（CUBICSPLINE 时为 in-tangent, value, out-tangent 三组） */
    val values: FloatArray,
    val interpolation: Interpolation = Interpolation.LINEAR,
) {
    val components: Int get() = when (path) { AnimPath.ROTATION -> 4; AnimPath.WEIGHTS -> 0; else -> 3 }
}

class MAnimation(var name: String) {
    val channels: MutableList<MChannel> = ArrayList()
    val duration: Float get() = channels.maxOfOrNull { it.times.lastOrNull() ?: 0f } ?: 0f
    val startTime: Float get() = channels.minOfOrNull { it.times.firstOrNull() ?: 0f } ?: 0f
}

/** 场景加载失败的可读原因（中英双语）。 */
class SceneLoadException(message: String, cause: Throwable? = null) : Exception(message, cause)
