package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.Vec3
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * 把 MScene 写成 glTF 2.0 二进制（.glb）（iOS GLBExporter.swift 的移植）：
 * 节点层级、网格（位置 / 法线 / UV / 顶点色 / 蒙皮）、PBR 材质与嵌入贴图、骨骼蒙皮、
 * 动画（按固定帧率烘焙成 TRS 线性关键帧）。输出经 Khronos glTF Validator 检查（CI）。
 */
class GlbExporter(private val options: Options = Options()) {
    data class Options(
        /** 动画烘焙帧率 */
        val bakeFps: Float = 30f,
        /** 贴图转换（App 渲染时把 WebP 转成 PNG）；返回 null 表示保持原样 */
        val imageTransform: ((MImage) -> MImage?)? = null,
        /** 隐藏的节点仍然导出（不带网格） */
        val dropHiddenMeshes: Boolean = true,
        /** 不导出动画（缩略图等只需要静态网格时） */
        val includeAnimations: Boolean = true,
        /** 渲染用：节点名改成 "moon_n<序号>"，App 据此把 Filament 实体对应回 MNode */
        val indexNames: Boolean = false,
    )

    data class Summary(val nodes: Int, val meshes: Int, val materials: Int, val textures: Int, val skins: Int, val animations: Int, val bytes: Int)

    private val bin = ByteArrayOutputStream()
    private val bufferViews = ArrayList<JsonObject>()
    private val accessors = ArrayList<JsonObject>()
    private val extensionsUsed = LinkedHashSet<String>()

    private fun align4() { while (bin.size() % 4 != 0) bin.write(0) }

    private fun addBufferView(data: ByteArray, target: Int? = null): Int {
        align4()
        val offset = bin.size()
        bin.write(data)
        val m = linkedMapOf<String, JsonElement>("buffer" to num(0), "byteOffset" to num(offset), "byteLength" to num(data.size))
        if (target != null) m["target"] = num(target)
        bufferViews.add(JsonObject(m))
        return bufferViews.size - 1
    }

    private fun num(v: Number) = JsonPrimitive(v)
    private fun str(v: String) = JsonPrimitive(v)
    private fun arr(vararg v: JsonElement) = JsonArray(v.toList())
    private fun floats(v: FloatArray) = JsonArray(v.map { JsonPrimitive(if (it.isFinite()) it else 0f) })

    private fun floatAccessor(values: FloatArray, type: String, comps: Int, minMax: Boolean, target: Int? = 34962): Int {
        val bb = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { bb.putFloat(if (it.isFinite()) it else 0f) }
        val view = addBufferView(bb.array(), target)
        val count = values.size / comps
        val m = linkedMapOf<String, JsonElement>("bufferView" to num(view), "componentType" to num(5126), "count" to num(count), "type" to str(type))
        if (minMax && count > 0) {
            val lo = FloatArray(comps) { Float.MAX_VALUE }
            val hi = FloatArray(comps) { -Float.MAX_VALUE }
            for (i in 0 until count) for (c in 0 until comps) {
                val v = values[i * comps + c]
                lo[c] = min(lo[c], v); hi[c] = max(hi[c], v)
            }
            m["min"] = floats(lo); m["max"] = floats(hi)
        }
        accessors.add(JsonObject(m))
        return accessors.size - 1
    }

    private fun uint16Accessor(values: IntArray, type: String, comps: Int): Int {
        val bb = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { bb.putShort(it.toShort()) }
        val view = addBufferView(bb.array(), 34962)
        accessors.add(JsonObject(linkedMapOf("bufferView" to num(view), "componentType" to num(5123), "count" to num(values.size / comps), "type" to str(type))))
        return accessors.size - 1
    }

    private fun indexAccessor(values: IntArray, vertexCount: Int): Int {
        val small = vertexCount < 65535
        val bb = ByteBuffer.allocate(values.size * (if (small) 2 else 4)).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { if (small) bb.putShort(it.toShort()) else bb.putInt(it) }
        val view = addBufferView(bb.array(), 34963)
        accessors.add(JsonObject(linkedMapOf("bufferView" to num(view), "componentType" to num(if (small) 5123 else 5125), "count" to num(values.size), "type" to str("SCALAR"))))
        return accessors.size - 1
    }

    // MARK: 顶点数据清理（Validator 要求）

    private fun unitNormals(n: FloatArray): FloatArray {
        val out = n.copyOf()
        for (i in 0 until out.size / 3) {
            val v = Vec3(out[i * 3], out[i * 3 + 1], out[i * 3 + 2])
            val l = v.length()
            val u = if (l > 1e-6f && l.isFinite()) v / l else Vec3(0f, 1f, 0f)
            out[i * 3] = u.x; out[i * 3 + 1] = u.y; out[i * 3 + 2] = u.z
        }
        return out
    }

    /** 每顶点取权重最大的 4 根骨骼并归一化；重复骨骼合并；权重为 0 的槽位骨骼号写 0。 */
    private fun skinData(p: MPrimitive, jointCount: Int): Pair<IntArray, FloatArray>? {
        val j0 = p.joints ?: return null
        val w0 = p.weights ?: return null
        val n = p.vertexCount
        val outJ = IntArray(n * 4)
        val outW = FloatArray(n * 4)
        val merged = HashMap<Int, Float>()
        for (v in 0 until n) {
            merged.clear()
            fun add(js: IntArray?, ws: FloatArray?) {
                if (js == null || ws == null) return
                for (k in 0 until 4) {
                    val w = ws.getOrElse(v * 4 + k) { 0f }
                    val j = js.getOrElse(v * 4 + k) { 0 }
                    if (w > 0f && w.isFinite() && j in 0 until jointCount) merged[j] = (merged[j] ?: 0f) + w
                }
            }
            add(j0, w0); add(p.joints1, p.weights1)
            val top = merged.entries.sortedByDescending { it.value }.take(4)
            val total = top.sumOf { it.value.toDouble() }.toFloat()
            if (total <= 1e-6f) { outJ[v * 4] = 0; outW[v * 4] = 1f; continue }
            top.forEachIndexed { k, e -> outJ[v * 4 + k] = e.key; outW[v * 4 + k] = e.value / total }
            // 修正浮点误差：让总和尽量精确为 1
            val sum = (0 until 4).sumOf { outW[v * 4 + it].toDouble() }.toFloat()
            outW[v * 4] += 1f - sum
        }
        return Pair(outJ, outW)
    }

    fun export(scene: MScene): Pair<ByteArray, Summary> {
        // 1. 节点编号（深度优先）
        val order = scene.allNodes()
        val index = HashMap<MNode, Int>()
        order.forEachIndexed { i, n -> index[n] = i }

        val meshIndex = HashMap<MMesh, Int>()
        val meshesJson = ArrayList<JsonObject>()
        val materialIndex = HashMap<MMaterial, Int>()
        val materialsJson = ArrayList<JsonObject>()
        val imageIndex = HashMap<MImage, Int>()
        val imagesJson = ArrayList<JsonObject>()
        val texturesJson = ArrayList<JsonObject>()
        val samplerIndex = HashMap<String, Int>()
        val samplersJson = ArrayList<JsonObject>()
        val skinIndex = HashMap<MSkin, Int>()
        val skinsJson = ArrayList<JsonObject>()
        val attrCache = HashMap<Pair<Int, String>, Int>()

        fun textureInfo(ref: MTextureRef?, extra: Map<String, JsonElement> = emptyMap()): JsonObject? {
            ref ?: return null
            val img = options.imageTransform?.invoke(ref.image) ?: ref.image
            val ii = imageIndex.getOrPut(img) {
                val view = addBufferView(img.bytes)
                imagesJson.add(JsonObject(linkedMapOf("bufferView" to num(view), "mimeType" to str(img.mimeType), "name" to str(img.name.ifEmpty { "image${imagesJson.size}" }))))
                imagesJson.size - 1
            }
            val sKey = "${ref.wrapS}/${ref.wrapT}/${ref.magFilter}/${ref.minFilter}"
            val si = samplerIndex.getOrPut(sKey) {
                val m = linkedMapOf<String, JsonElement>("wrapS" to num(ref.wrapS), "wrapT" to num(ref.wrapT))
                ref.magFilter?.let { m["magFilter"] = num(it) }
                ref.minFilter?.let { m["minFilter"] = num(it) }
                samplersJson.add(JsonObject(m)); samplersJson.size - 1
            }
            val tex = if (img.mimeType == "image/webp") {
                extensionsUsed.add("EXT_texture_webp")
                JsonObject(linkedMapOf("sampler" to num(si), "extensions" to JsonObject(mapOf("EXT_texture_webp" to JsonObject(mapOf("source" to num(ii)))))))
            } else JsonObject(linkedMapOf("sampler" to num(si), "source" to num(ii)))
            texturesJson.add(tex)
            val m = linkedMapOf<String, JsonElement>("index" to num(texturesJson.size - 1))
            if (ref.texCoord != 0) m["texCoord"] = num(ref.texCoord)
            m.putAll(extra)
            return JsonObject(m)
        }

        fun material(mat: MMaterial): Int = materialIndex.getOrPut(mat) {
            val pbr = linkedMapOf<String, JsonElement>(
                "baseColorFactor" to floats(FloatArray(4) { mat.baseColor[it].coerceIn(0f, 1f) }),
                "metallicFactor" to num(mat.metallic.coerceIn(0f, 1f)),
                "roughnessFactor" to num(mat.roughness.coerceIn(0f, 1f)),
            )
            textureInfo(mat.baseColorTexture)?.let { pbr["baseColorTexture"] = it }
            textureInfo(mat.metallicRoughnessTexture)?.let { pbr["metallicRoughnessTexture"] = it }
            val m = linkedMapOf<String, JsonElement>("name" to str(mat.name), "pbrMetallicRoughness" to JsonObject(pbr))
            mat.normalTexture?.let { nt -> textureInfo(nt, if (nt.scale != 1f) mapOf("scale" to num(nt.scale)) else emptyMap())?.let { m["normalTexture"] = it } }
            mat.occlusionTexture?.let { o -> textureInfo(o, if (o.scale != 1f) mapOf("strength" to num(o.scale.coerceIn(0f, 1f))) else emptyMap())?.let { m["occlusionTexture"] = it } }
            textureInfo(mat.emissiveTexture)?.let { m["emissiveTexture"] = it }
            val e = mat.emissive
            if (e.x > 0 || e.y > 0 || e.z > 0) m["emissiveFactor"] = floats(floatArrayOf(e.x.coerceIn(0f, 1f), e.y.coerceIn(0f, 1f), e.z.coerceIn(0f, 1f)))
            when (mat.alphaMode) {
                AlphaMode.BLEND -> m["alphaMode"] = str("BLEND")
                AlphaMode.MASK -> { m["alphaMode"] = str("MASK"); m["alphaCutoff"] = num(mat.alphaCutoff) }
                AlphaMode.OPAQUE -> Unit
            }
            if (mat.doubleSided) m["doubleSided"] = JsonPrimitive(true)
            val ext = linkedMapOf<String, JsonElement>()
            if (mat.unlit) { ext["KHR_materials_unlit"] = JsonObject(emptyMap()); extensionsUsed.add("KHR_materials_unlit") }
            if (mat.emissiveStrength > 1f && (e.x > 0 || e.y > 0 || e.z > 0)) {
                ext["KHR_materials_emissive_strength"] = JsonObject(mapOf("emissiveStrength" to num(mat.emissiveStrength)))
                extensionsUsed.add("KHR_materials_emissive_strength")
            }
            if (ext.isNotEmpty()) m["extensions"] = JsonObject(ext)
            materialsJson.add(JsonObject(m))
            materialsJson.size - 1
        }

        fun cached(arr: Any, kind: String, make: () -> Int): Int = attrCache.getOrPut(Pair(System.identityHashCode(arr), kind), make)

        fun mesh(node: MNode, mesh: MMesh): Int? {
            meshIndex[mesh]?.let { return it }
            val jointCount = node.skin?.joints?.size ?: 0
            val prims = ArrayList<JsonObject>()
            for (p in mesh.primitives) {
                if (p.indices.isEmpty() || p.vertexCount == 0) continue
                val vc = p.vertexCount
                val idx = p.indices.filter { it in 0 until vc }.toIntArray()
                val clean = IntArray(idx.size - idx.size % 3) { idx[it] }
                if (clean.isEmpty() && p.mode == PrimitiveMode.TRIANGLES) continue
                val attrs = linkedMapOf<String, JsonElement>()
                attrs["POSITION"] = num(cached(p.positions, "pos") { floatAccessor(p.positions, "VEC3", 3, true) })
                p.normals?.takeIf { it.size == vc * 3 }?.let { n -> attrs["NORMAL"] = num(cached(n, "nrm") { floatAccessor(unitNormals(n), "VEC3", 3, false) }) }
                p.uv0?.takeIf { it.size == vc * 2 }?.let { u -> attrs["TEXCOORD_0"] = num(cached(u, "uv0") { floatAccessor(u, "VEC2", 2, false) }) }
                p.uv1?.takeIf { it.size == vc * 2 }?.let { u -> attrs["TEXCOORD_1"] = num(cached(u, "uv1") { floatAccessor(u, "VEC2", 2, false) }) }
                p.colors?.takeIf { it.size == vc * 4 }?.let { c ->
                    attrs["COLOR_0"] = num(cached(c, "col") { floatAccessor(FloatArray(c.size) { c[it].coerceIn(0f, 1f) }, "VEC4", 4, false) })
                }
                if (node.skin != null && jointCount > 0) {
                    val jArr = p.joints
                    if (jArr != null) {
                        val key = System.identityHashCode(jArr)
                        val ja = attrCache[Pair(key, "joints")]
                        if (ja != null) {
                            attrs["JOINTS_0"] = num(ja); attrs["WEIGHTS_0"] = num(attrCache[Pair(key, "weights")]!!)
                        } else skinData(p, jointCount)?.let { (j, w) ->
                            val a = uint16Accessor(j, "VEC4", 4); val b = floatAccessor(w, "VEC4", 4, false)
                            attrCache[Pair(key, "joints")] = a; attrCache[Pair(key, "weights")] = b
                            attrs["JOINTS_0"] = num(a); attrs["WEIGHTS_0"] = num(b)
                        }
                    }
                }
                val m = linkedMapOf<String, JsonElement>("attributes" to JsonObject(attrs), "indices" to num(indexAccessor(clean, vc)))
                p.material?.let { m["material"] = num(material(it)) }
                if (p.mode != PrimitiveMode.TRIANGLES) m["mode"] = num(p.mode.gl)
                prims.add(JsonObject(m))
            }
            if (prims.isEmpty()) return null
            meshesJson.add(JsonObject(linkedMapOf("name" to str(mesh.name.ifEmpty { "Mesh" }), "primitives" to JsonArray(prims))))
            return (meshesJson.size - 1).also { meshIndex[mesh] = it }
        }

        fun skin(s: MSkin): Int? = skinIndex[s] ?: run {
            val joints = s.joints.mapNotNull { index[it] }
            if (joints.size != s.joints.size || joints.isEmpty()) return null
            val ibm = FloatArray(joints.size * 16) { if (it < s.inverseBind.size) s.inverseBind[it] else if (it % 16 % 5 == 0) 1f else 0f }
            // Validator：逆绑定矩阵最后一行必须是 (0,0,0,1)
            for (j in joints.indices) { ibm[j * 16 + 3] = 0f; ibm[j * 16 + 7] = 0f; ibm[j * 16 + 11] = 0f; ibm[j * 16 + 15] = 1f }
            val acc = floatAccessor(ibm, "MAT4", 16, false, null)
            skinsJson.add(JsonObject(linkedMapOf("name" to str(s.name.ifEmpty { "Skin" }), "inverseBindMatrices" to num(acc), "joints" to JsonArray(joints.map { num(it) }))))
            (skinsJson.size - 1).also { skinIndex[s] = it }
        }

        // 2. 节点 / 网格 / 蒙皮
        val nodesJson = order.mapIndexed { ni, n ->
            val m = linkedMapOf<String, JsonElement>("name" to str(if (options.indexNames) "$INDEX_PREFIX$ni" else n.name))
            if (n.children.isNotEmpty()) m["children"] = JsonArray(n.children.map { num(index[it]!!) })
            if (n.translation != Vec3.ZERO) m["translation"] = floats(n.translation.toArray())
            val q = n.rotation.normalized()
            if (abs(q.w) < 0.999999f) m["rotation"] = floats(floatArrayOf(q.x, q.y, q.z, q.w))
            if (n.scale != Vec3(1f)) m["scale"] = floats(n.scale.toArray())
            val mesh = n.mesh
            if (mesh != null && !(options.dropHiddenMeshes && n.hiddenInTree())) {
                mesh(n, mesh)?.let { mi ->
                    m["mesh"] = num(mi)
                    n.skin?.let { s -> skin(s)?.let { m["skin"] = num(it) } }
                }
            }
            JsonObject(m)
        }

        // 3. 动画（烘焙）
        val animationsJson = if (options.includeAnimations) scene.animations.mapNotNull { bake(it, index) } else emptyList()

        // 4. 输出
        val root = linkedMapOf<String, JsonElement>(
            "asset" to JsonObject(linkedMapOf("version" to str("2.0"), "generator" to str("Moon Studio for Android"))),
            "scene" to num(0),
            "scenes" to arr(JsonObject(linkedMapOf("name" to str(scene.name), "nodes" to JsonArray(scene.roots.map { num(index[it]!!) })))),
            "nodes" to JsonArray(nodesJson),
        )
        if (meshesJson.isNotEmpty()) root["meshes"] = JsonArray(meshesJson)
        if (materialsJson.isNotEmpty()) root["materials"] = JsonArray(materialsJson)
        if (texturesJson.isNotEmpty()) { root["textures"] = JsonArray(texturesJson); root["samplers"] = JsonArray(samplersJson); root["images"] = JsonArray(imagesJson) }
        if (skinsJson.isNotEmpty()) root["skins"] = JsonArray(skinsJson)
        if (animationsJson.isNotEmpty()) root["animations"] = JsonArray(animationsJson)
        align4()
        if (bin.size() > 0) {
            root["buffers"] = arr(JsonObject(mapOf("byteLength" to num(bin.size()))))
            root["bufferViews"] = JsonArray(bufferViews)
            root["accessors"] = JsonArray(accessors)
        }
        if (extensionsUsed.isNotEmpty()) root["extensionsUsed"] = JsonArray(extensionsUsed.map { str(it) })

        val jsonBytes = JsonObject(root).toString().toByteArray(Charsets.UTF_8)
        val jsonPadded = jsonBytes.copyOf(jsonBytes.size + (4 - jsonBytes.size % 4) % 4).also { for (i in jsonBytes.size until it.size) it[i] = 0x20 }
        val binBytes = bin.toByteArray()
        val total = 12 + 8 + jsonPadded.size + (if (binBytes.isNotEmpty()) 8 + binBytes.size else 0)
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67); out.putInt(2); out.putInt(total)
        out.putInt(jsonPadded.size); out.putInt(0x4E4F534A); out.put(jsonPadded)
        if (binBytes.isNotEmpty()) { out.putInt(binBytes.size); out.putInt(0x004E4942); out.put(binBytes) }
        val summary = Summary(order.size, meshesJson.size, materialsJson.size, imagesJson.size, skinsJson.size, animationsJson.size, total)
        return Pair(out.array(), summary)
    }

    /** 均匀采样动画（时间戳严格递增，从 0 开始）；只写变化的通道，四元数保持连续。 */
    private fun bake(anim: MAnimation, index: Map<MNode, Int>): JsonObject? {
        val start = anim.startTime
        val duration = anim.duration - start
        if (!(duration > 1e-4f)) return null
        val frames = max(2, ceil(duration * options.bakeFps).toInt() + 1)
        val times = FloatArray(frames) { duration * it / (frames - 1) }
        val byNode = anim.channels.filter { index.containsKey(it.node) }.groupBy { it.node }
        if (byNode.isEmpty()) return null
        val input = floatAccessor(times, "SCALAR", 1, true, null)
        val samplers = ArrayList<JsonObject>()
        val channels = ArrayList<JsonObject>()
        for ((node, chans) in byNode) {
            for (path in listOf(AnimPath.TRANSLATION, AnimPath.ROTATION, AnimPath.SCALE)) {
                val c = chans.firstOrNull { it.path == path } ?: continue
                val comps = if (path == AnimPath.ROTATION) 4 else 3
                val values = FloatArray(frames * comps)
                var prev: Quat? = null
                for (f in 0 until frames) {
                    val v = SceneEval.sample(c, start + times[f]) ?: continue
                    if (path == AnimPath.ROTATION) {
                        var q = Quat(v[0], v[1], v[2], v[3]).normalized()
                        if (prev != null && prev.dot(q) < 0) q = -q
                        prev = q
                        values[f * 4] = q.x; values[f * 4 + 1] = q.y; values[f * 4 + 2] = q.z; values[f * 4 + 3] = q.w
                    } else for (k in 0 until 3) values[f * 3 + k] = v[k]
                }
                val output = floatAccessor(values, if (comps == 4) "VEC4" else "VEC3", comps, false, null)
                samplers.add(JsonObject(linkedMapOf("input" to num(input), "interpolation" to str("LINEAR"), "output" to num(output))))
                channels.add(JsonObject(linkedMapOf("sampler" to num(samplers.size - 1), "target" to JsonObject(linkedMapOf("node" to num(index[node]!!), "path" to str(path.gltf))))))
            }
        }
        if (channels.isEmpty()) return null
        return JsonObject(linkedMapOf("name" to str(anim.name), "channels" to JsonArray(channels), "samplers" to JsonArray(samplers)))
    }

    companion object {
        const val INDEX_PREFIX = "moon_n"

        fun export(scene: MScene, options: Options = Options()): Pair<ByteArray, Summary> = GlbExporter(options).export(scene)
    }
}
