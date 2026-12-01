package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.nativebridge.MoonNative
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

// 小工具：读 JSON
internal fun JsonObject.obj(k: String) = this[k] as? JsonObject
internal fun JsonObject.arr(k: String) = this[k] as? JsonArray
internal fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.num(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
internal fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
internal fun JsonArray.objs() = mapNotNull { it as? JsonObject }
internal fun JsonArray.floats() = map { (it as JsonPrimitive).doubleOrNull?.toFloat() ?: 0f }.toFloatArray()

/**
 * glTF 2.0 / GLB 读取器（纯 Kotlin，几何解压走 libmoonnative）：
 * Draco（KHR_draco_mesh_compression）、Meshopt（EXT_meshopt_compression）、KHR_mesh_quantization、
 * WebP 贴图（EXT_texture_webp）、蒙皮、动画、变形目标。Tripo 生成的 GLB（Draco + WebP）可以直接打开。
 */
class GltfLoader private constructor(
    private val json: JsonObject,
    private val bin: ByteArray?,
    private val resolve: (String) -> ByteArray?,
) {
    companion object {
        private const val GLB_MAGIC = 0x46546C67
        private const val CHUNK_JSON = 0x4E4F534A
        private const val CHUNK_BIN = 0x004E4942

        /** 加载前检查：iOS 版 GLTFInspector 同样的规则（KTX2 / Basis 贴图解不了）。 */
        val unsupported = mapOf("KHR_texture_basisu" to "KTX2 / Basis 贴图")

        fun load(file: File): MScene {
            val dir = file.absoluteFile.parentFile
            return load(file.readBytes(), file.nameWithoutExtension) { uri ->
                val name = URLDecoder.decode(uri.replace("+", "%2B"), "UTF-8")
                val f = File(dir, name)
                when {
                    f.isFile -> f.readBytes()
                    File(dir, uri).isFile -> File(dir, uri).readBytes()
                    else -> {
                        // 子目录 / 大小写不同时按文件名查找
                        val base = name.substringAfterLast('/').lowercase()
                        dir?.walkTopDown()?.maxDepth(3)?.firstOrNull { it.isFile && it.name.lowercase() == base }?.readBytes()
                    }
                }
            }
        }

        fun load(bytes: ByteArray, name: String = "Scene", resolve: (String) -> ByteArray? = { null }): MScene {
            val (json, bin) = split(bytes)
            checkSupported(json)
            return GltfLoader(json, bin, resolve).build().also { it.name = name }
        }

        /** GLB → (JSON, BIN)；.gltf 文本直接解析。 */
        fun split(bytes: ByteArray): Pair<JsonObject, ByteArray?> {
            if (bytes.size >= 12 && ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int == GLB_MAGIC) {
                val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                b.position(12)
                var json: JsonObject? = null
                var bin: ByteArray? = null
                while (b.remaining() >= 8) {
                    val len = b.int
                    val type = b.int
                    if (len < 0 || len > b.remaining()) break
                    val chunk = ByteArray(len)
                    b.get(chunk)
                    when (type) {
                        CHUNK_JSON -> json = parseJson(chunk)
                        CHUNK_BIN -> if (bin == null) bin = chunk
                    }
                }
                return Pair(json ?: throw invalid(), bin)
            }
            return Pair(parseJson(bytes), null)
        }

        private fun invalid() = SceneLoadException("不是有效的 glTF/GLB 文件（文件头损坏或下载不完整）。 / Not a valid glTF/GLB file (corrupt header or incomplete download).")

        private fun parseJson(b: ByteArray): JsonObject = try {
            Json.parseToJsonElement(b.toString(Charsets.UTF_8).trimEnd('\u0000', ' ')) as? JsonObject ?: throw invalid()
        } catch (e: SceneLoadException) { throw e } catch (e: Exception) { throw invalid() }

        fun checkSupported(json: JsonObject) {
            val required = json.arr("extensionsRequired")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val blocked = required.mapNotNull { unsupported[it] }.toSortedSet()
            if (blocked.isNotEmpty()) {
                throw SceneLoadException(
                    "这个模型使用了${blocked.joinToString("、")}，Android 端暂时无法解码。请在导出时选择 PNG/JPG 贴图，或用 Blender 导入后重新导出 GLB。\n" +
                        "This model uses ${blocked.joinToString(", ")}, which can't be decoded yet. Export with PNG/JPG textures, or re-export the GLB from Blender.",
                )
            }
        }
    }

    private val buffers = HashMap<Int, ByteArray>()
    private val views = HashMap<Int, ByteArray>()
    private val images = HashMap<Int, MImage?>()
    private val materials = HashMap<Int, MMaterial>()
    private val meshes = HashMap<Int, MMesh>()
    private val defaultMaterial by lazy { MMaterial("Default").also { it.metallic = 0f; it.roughness = 0.6f } }

    private fun list(k: String) = json.arr(k)?.objs() ?: emptyList()

    private fun buffer(i: Int): ByteArray = buffers.getOrPut(i) {
        val b = list("buffers").getOrNull(i) ?: throw SceneLoadException("glTF: buffer $i 不存在 / missing")
        val uri = b.str("uri")
        when {
            uri == null -> bin ?: ByteArray(b.int("byteLength") ?: 0)   // EXT_meshopt 的占位 buffer 没有数据
            uri.startsWith("data:") -> Base64.getDecoder().decode(uri.substringAfter(","))
            else -> resolve(uri) ?: throw SceneLoadException("找不到 glTF 引用的文件「$uri」。导入时请把 .bin 和贴图一起选上。 / Missing file \"$uri\"; import the .bin and textures together.")
        }
    }

    private fun view(i: Int): ByteArray = views.getOrPut(i) {
        val v = list("bufferViews")[i]
        val mo = v.obj("extensions")?.obj("EXT_meshopt_compression")
        if (mo != null) {
            val src = buffer(mo.int("buffer")!!)
            val off = mo.int("byteOffset") ?: 0
            val len = mo.int("byteLength")!!
            val mode = when (mo.str("mode")) { "ATTRIBUTES" -> 0; "TRIANGLES" -> 1; "INDICES" -> 2; else -> 0 }
            val filter = when (mo.str("filter")) { "OCTAHEDRAL" -> 1; "QUATERNION" -> 2; "EXPONENTIAL" -> 3; else -> 0 }
            MoonNative.meshoptDecode(src.copyOfRange(off, off + len), mo.int("count")!!, mo.int("byteStride")!!, mode, filter)
        } else {
            val buf = buffer(v.int("buffer") ?: 0)
            val off = v.int("byteOffset") ?: 0
            val len = v.int("byteLength") ?: 0
            if (off + len > buf.size) throw SceneLoadException("glTF: bufferView $i 越界（文件不完整） / out of range (truncated file)")
            buf.copyOfRange(off, off + len)
        }
    }

    private fun viewStride(i: Int): Int {
        val v = list("bufferViews")[i]
        return v.obj("extensions")?.obj("EXT_meshopt_compression")?.int("byteStride") ?: v.int("byteStride") ?: 0
    }

    private fun compCount(type: String) = when (type) { "SCALAR" -> 1; "VEC2" -> 2; "VEC3" -> 3; "VEC4" -> 4; "MAT2" -> 4; "MAT3" -> 9; "MAT4" -> 16; else -> 1 }
    private fun compSize(ct: Int) = when (ct) { 5120, 5121 -> 1; 5122, 5123 -> 2; else -> 4 }

    private fun readComponent(b: ByteBuffer, pos: Int, ct: Int, normalized: Boolean): Float = when (ct) {
        5126 -> b.getFloat(pos)
        5120 -> b.get(pos).toFloat().let { if (normalized) maxOf(it / 127f, -1f) else it }
        5121 -> (b.get(pos).toInt() and 0xFF).toFloat().let { if (normalized) it / 255f else it }
        5122 -> b.getShort(pos).toFloat().let { if (normalized) maxOf(it / 32767f, -1f) else it }
        5123 -> (b.getShort(pos).toInt() and 0xFFFF).toFloat().let { if (normalized) it / 65535f else it }
        5125 -> (b.getInt(pos).toLong() and 0xFFFFFFFFL).toFloat()
        else -> 0f
    }

    /** 读 accessor 成 float（处理 stride、量化归一化、sparse）。 */
    fun floats(index: Int): FloatArray {
        val a = list("accessors")[index]
        val comps = compCount(a.str("type") ?: "SCALAR")
        val count = a.int("count") ?: 0
        val ct = a.int("componentType") ?: 5126
        val normalized = a.bool("normalized") ?: false
        val out = FloatArray(count * comps)
        val bv = a.int("bufferView")
        if (bv != null) {
            val data = view(bv)
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val elem = comps * compSize(ct)
            val stride = viewStride(bv).takeIf { it > 0 } ?: elem
            val off = a.int("byteOffset") ?: 0
            for (i in 0 until count) {
                val base = off + i * stride
                for (c in 0 until comps) {
                    val pos = base + c * compSize(ct)
                    if (pos + compSize(ct) <= data.size) out[i * comps + c] = readComponent(b, pos, ct, normalized)
                }
            }
        }
        a.obj("sparse")?.let { sp ->
            val n = sp.int("count") ?: 0
            val idx = sp.obj("indices")!!
            val vals = sp.obj("values")!!
            val ib = ByteBuffer.wrap(view(idx.int("bufferView")!!)).order(ByteOrder.LITTLE_ENDIAN)
            val vb = ByteBuffer.wrap(view(vals.int("bufferView")!!)).order(ByteOrder.LITTLE_ENDIAN)
            val ict = idx.int("componentType") ?: 5125
            val ioff = idx.int("byteOffset") ?: 0
            val voff = vals.int("byteOffset") ?: 0
            for (k in 0 until n) {
                val target = readComponent(ib, ioff + k * compSize(ict), ict, false).toInt()
                for (c in 0 until comps) out[target * comps + c] = readComponent(vb, voff + (k * comps + c) * compSize(ct), ct, normalized)
            }
        }
        return out
    }

    fun ints(index: Int): IntArray = floats(index).let { f -> IntArray(f.size) { f[it].toLong().toInt() } }

    private fun accessorCount(index: Int) = list("accessors")[index].int("count") ?: 0

    // MARK: 贴图与材质

    private fun image(i: Int): MImage? = images.getOrPut(i) {
        val im = list("images").getOrNull(i) ?: return@getOrPut null
        val bytes = when {
            im.int("bufferView") != null -> view(im.int("bufferView")!!)
            im.str("uri")?.startsWith("data:") == true -> Base64.getDecoder().decode(im.str("uri")!!.substringAfter(","))
            im.str("uri") != null -> resolve(im.str("uri")!!)
            else -> null
        } ?: return@getOrPut null
        val mime = ImageInfo.mimeType(bytes) ?: im.str("mimeType") ?: "image/png"
        MImage(bytes, mime, im.str("name") ?: im.str("uri")?.substringAfterLast('/') ?: "image$i")
    }

    private fun textureRef(info: JsonObject?): MTextureRef? {
        info ?: return null
        val tex = list("textures").getOrNull(info.int("index") ?: return null) ?: return null
        val ext = tex.obj("extensions")
        val src = ext?.obj("EXT_texture_webp")?.int("source") ?: tex.int("source") ?: ext?.obj("KHR_texture_basisu")?.int("source") ?: return null
        val img = image(src) ?: return null
        return MTextureRef(img, info.int("texCoord") ?: 0).also { r ->
            tex.int("sampler")?.let { list("samplers").getOrNull(it) }?.let { s ->
                r.wrapS = s.int("wrapS") ?: 10497; r.wrapT = s.int("wrapT") ?: 10497
                r.magFilter = s.int("magFilter"); r.minFilter = s.int("minFilter")
            }
            r.scale = (info.num("scale") ?: info.num("strength") ?: 1.0).toFloat()
        }
    }

    private fun material(i: Int): MMaterial = materials.getOrPut(i) {
        val m = list("materials")[i]
        val mat = MMaterial(m.str("name") ?: "Material $i")
        val pbr = m.obj("pbrMetallicRoughness")
        pbr?.arr("baseColorFactor")?.floats()?.takeIf { it.size == 4 }?.let { mat.baseColor = it }
        mat.metallic = (pbr?.num("metallicFactor") ?: 1.0).toFloat()
        mat.roughness = (pbr?.num("roughnessFactor") ?: 1.0).toFloat()
        mat.baseColorTexture = textureRef(pbr?.obj("baseColorTexture"))
        mat.metallicRoughnessTexture = textureRef(pbr?.obj("metallicRoughnessTexture"))
        mat.normalTexture = textureRef(m.obj("normalTexture"))
        mat.occlusionTexture = textureRef(m.obj("occlusionTexture"))
        mat.emissiveTexture = textureRef(m.obj("emissiveTexture"))
        m.arr("emissiveFactor")?.floats()?.takeIf { it.size == 3 }?.let { mat.emissive = Vec3(it[0], it[1], it[2]) }
        m.obj("extensions")?.obj("KHR_materials_emissive_strength")?.num("emissiveStrength")?.let { mat.emissiveStrength = it.toFloat() }
        mat.unlit = m.obj("extensions")?.obj("KHR_materials_unlit") != null
        mat.alphaMode = when (m.str("alphaMode")) { "MASK" -> AlphaMode.MASK; "BLEND" -> AlphaMode.BLEND; else -> AlphaMode.OPAQUE }
        mat.alphaCutoff = (m.num("alphaCutoff") ?: 0.5).toFloat()
        mat.doubleSided = m.bool("doubleSided") ?: false
        mat
    }

    // MARK: 网格

    private fun normalizeDraco(values: FloatArray, dataType: Int, accessor: JsonObject?): FloatArray {
        if (accessor?.bool("normalized") != true) return values
        val div = when (dataType) { 1 -> 127f; 2 -> 255f; 3 -> 32767f; 4 -> 65535f; else -> return values }
        return FloatArray(values.size) { maxOf(values[it] / div, -1f) }
    }

    private fun triangulate(mode: PrimitiveMode, idx: IntArray): IntArray = when (mode) {
        PrimitiveMode.TRIANGLE_STRIP -> {
            val out = ArrayList<Int>()
            for (i in 0 until idx.size - 2) {
                if (i % 2 == 0) { out += idx[i]; out += idx[i + 1]; out += idx[i + 2] } else { out += idx[i + 1]; out += idx[i]; out += idx[i + 2] }
            }
            out.toIntArray()
        }
        PrimitiveMode.TRIANGLE_FAN -> {
            val out = ArrayList<Int>()
            for (i in 1 until idx.size - 1) { out += idx[0]; out += idx[i]; out += idx[i + 1] }
            out.toIntArray()
        }
        else -> idx
    }

    private fun primitive(p: JsonObject): MPrimitive? {
        val attrs = p.obj("attributes") ?: return null
        val accessors = list("accessors")
        val draco = p.obj("extensions")?.obj("KHR_draco_mesh_compression")
        val get: (String) -> FloatArray?
        var indices: IntArray?
        if (draco != null) {
            val dAttrs = draco.obj("attributes") ?: JsonObject(emptyMap())
            val ids = dAttrs.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.intOrNull?.let { k to it } }.toMap()
            val decoded = MoonNative.dracoDecode(view(draco.int("bufferView")!!), ids.values.toIntArray())
            get = { name ->
                val id = ids[name]
                val att = id?.let { decoded.attributes[it] }
                if (att != null) normalizeDraco(att.values, att.dataType, attrs.int(name)?.let { accessors.getOrNull(it) })
                else attrs.int(name)?.let { floats(it) }
            }
            indices = decoded.indices
        } else {
            get = { name -> attrs.int(name)?.let { floats(it) } }
            indices = p.int("indices")?.let { ints(it) }
        }
        val positions = get("POSITION") ?: return null
        val mode = PrimitiveMode.of(p.int("mode") ?: 4)
        val vcount = positions.size / 3
        val idx = triangulate(mode, indices ?: IntArray(vcount) { it })
        val prim = MPrimitive(positions, idx)
        prim.mode = if (mode == PrimitiveMode.TRIANGLE_STRIP || mode == PrimitiveMode.TRIANGLE_FAN) PrimitiveMode.TRIANGLES else mode
        prim.normals = get("NORMAL")
        prim.uv0 = get("TEXCOORD_0")
        prim.uv1 = get("TEXCOORD_1")
        prim.tangents = get("TANGENT")
        get("COLOR_0")?.let { c ->
            val comps = if (vcount > 0) c.size / vcount else 4
            prim.colors = if (comps == 4) c else FloatArray(vcount * 4) { i -> if (i % 4 == 3) 1f else c[(i / 4) * 3 + i % 4] }
        }
        prim.joints = get("JOINTS_0")?.let { f -> IntArray(f.size) { f[it].toInt() } }
        prim.weights = get("WEIGHTS_0")
        prim.joints1 = get("JOINTS_1")?.let { f -> IntArray(f.size) { f[it].toInt() } }
        prim.weights1 = get("WEIGHTS_1")
        p.arr("targets")?.objs()?.forEach { t ->
            prim.morphTargets.add(MMorphTarget(t.int("POSITION")?.let { floats(it) }, t.int("NORMAL")?.let { floats(it) }))
        }
        prim.material = p.int("material")?.let { material(it) } ?: defaultMaterial
        return prim
    }

    private fun mesh(i: Int): MMesh = meshes.getOrPut(i) {
        val m = list("meshes")[i]
        MMesh(m.str("name") ?: "Mesh $i").also { mm ->
            m.arr("primitives")?.objs()?.forEach { p -> primitive(p)?.let { mm.primitives.add(it) } }
        }
    }

    // MARK: 场景

    private fun build(): MScene {
        val scene = MScene()
        val jNodes = list("nodes")
        val nodes = jNodes.mapIndexed { i, n -> MNode(n.str("name") ?: "Node $i") }
        val hasParent = BooleanArray(nodes.size)
        jNodes.forEachIndexed { i, n ->
            val node = nodes[i]
            val matrix = n.arr("matrix")?.floats()
            if (matrix != null && matrix.size == 16) {
                node.localMatrixValue = Mat4(matrix)
            } else {
                n.arr("translation")?.floats()?.let { node.translation = Vec3(it[0], it[1], it[2]) }
                n.arr("rotation")?.floats()?.let { node.rotation = Quat(it[0], it[1], it[2], it[3]).normalized() }
                n.arr("scale")?.floats()?.let { node.scale = Vec3(it[0], it[1], it[2]) }
            }
            n.int("mesh")?.let { node.mesh = mesh(it) }
            node.hasLightOrCamera = n.int("camera") != null || n.obj("extensions")?.obj("KHR_lights_punctual") != null
            n.arr("children")?.forEach { c ->
                val ci = (c as JsonPrimitive).intOrNull ?: return@forEach
                if (ci in nodes.indices && !hasParent[ci] && ci != i) { node.addChild(nodes[ci]); hasParent[ci] = true }
            }
        }
        // 蒙皮
        val skins = list("skins").mapIndexed { si, s ->
            MSkin(s.str("name") ?: "Skin $si").also { skin ->
                skin.joints = s.arr("joints")?.mapNotNull { (it as JsonPrimitive).intOrNull?.let { j -> nodes.getOrNull(j) } }?.toMutableList() ?: ArrayList()
                skin.joints.forEach { it.isJoint = true }
                skin.inverseBind = s.int("inverseBindMatrices")?.let { floats(it) }
                    ?: FloatArray(skin.joints.size * 16) { if (it % 16 % 5 == 0) 1f else 0f }
                skin.skeleton = s.int("skeleton")?.let { nodes.getOrNull(it) }
            }
        }
        jNodes.forEachIndexed { i, n -> n.int("skin")?.let { nodes[i].skin = skins.getOrNull(it) } }

        val sceneIndex = json.int("scene") ?: 0
        val sceneRoots = list("scenes").getOrNull(sceneIndex)?.arr("nodes")?.mapNotNull { (it as JsonPrimitive).intOrNull }
        val roots = sceneRoots ?: nodes.indices.filter { !hasParent[it] }
        for (r in roots) if (r in nodes.indices && nodes[r].parent == null) scene.addRoot(nodes[r])

        // 动画
        list("animations").forEachIndexed { ai, a ->
            val anim = MAnimation(a.str("name")?.takeIf { it.isNotEmpty() } ?: "动画 ${ai + 1}")
            val samplers = a.arr("samplers")?.objs() ?: emptyList()
            a.arr("channels")?.objs()?.forEach { c ->
                val target = c.obj("target") ?: return@forEach
                val node = target.int("node")?.let { nodes.getOrNull(it) } ?: return@forEach
                val path = AnimPath.of(target.str("path") ?: "") ?: return@forEach
                if (path == AnimPath.WEIGHTS) return@forEach
                val s = samplers.getOrNull(c.int("sampler") ?: -1) ?: return@forEach
                val times = floats(s.int("input") ?: return@forEach)
                val values = floats(s.int("output") ?: return@forEach)
                val interp = when (s.str("interpolation")) { "STEP" -> Interpolation.STEP; "CUBICSPLINE" -> Interpolation.CUBICSPLINE; else -> Interpolation.LINEAR }
                if (times.isNotEmpty()) anim.channels.add(MChannel(node, path, times, values, interp))
            }
            if (anim.channels.isNotEmpty()) scene.animations.add(anim)
        }
        return scene
    }
}
