package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Vec3
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** OBJ（含 .mtl 与贴图）、STL（二进制 / ASCII）、PLY（ASCII / 二进制）读取器。都是静态网格。 */
object SimpleFormats {
    private fun singleNodeScene(name: String, mesh: MMesh): MScene {
        if (mesh.primitives.isEmpty() || mesh.primitives.all { it.indices.isEmpty() }) {
            throw SceneLoadException("文件里没有可显示的场景。 / The file has no displayable geometry.")
        }
        return MScene().also { s ->
            s.name = name
            s.addRoot(MNode(name).also { it.mesh = mesh })
        }
    }

    private fun defaultMaterial() = MMaterial("Default").also { it.metallic = 0f; it.roughness = 0.6f; it.baseColor = floatArrayOf(0.8f, 0.8f, 0.8f, 1f) }

    /** 平面法线（每个三角形独立顶点时使用）。 */
    fun flatNormals(positions: FloatArray, indices: IntArray): FloatArray {
        val n = FloatArray(positions.size)
        var t = 0
        while (t + 2 < indices.size) {
            val a = indices[t]; val b = indices[t + 1]; val c = indices[t + 2]
            val pa = Vec3(positions[a * 3], positions[a * 3 + 1], positions[a * 3 + 2])
            val pb = Vec3(positions[b * 3], positions[b * 3 + 1], positions[b * 3 + 2])
            val pc = Vec3(positions[c * 3], positions[c * 3 + 1], positions[c * 3 + 2])
            val fn = (pb - pa).cross(pc - pa)
            for (v in intArrayOf(a, b, c)) { n[v * 3] += fn.x; n[v * 3 + 1] += fn.y; n[v * 3 + 2] += fn.z }
            t += 3
        }
        for (i in 0 until n.size / 3) {
            val v = Vec3(n[i * 3], n[i * 3 + 1], n[i * 3 + 2]).normalized()
            val ok = v.length() > 0.5f
            n[i * 3] = if (ok) v.x else 0f; n[i * 3 + 1] = if (ok) v.y else 1f; n[i * 3 + 2] = if (ok) v.z else 0f
        }
        return n
    }

    // MARK: STL

    fun loadStl(file: File): MScene = loadStl(file.readBytes(), file.nameWithoutExtension)

    fun loadStl(bytes: ByteArray, name: String): MScene {
        val isAscii = bytes.size > 5 && String(bytes, 0, 5, Charsets.US_ASCII).lowercase() == "solid" &&
            String(bytes, 0, minOf(bytes.size, 1024), Charsets.US_ASCII).contains("facet")
        val positions = ArrayList<Float>()
        if (isAscii) {
            for (line in bytes.toString(Charsets.US_ASCII).lineSequence()) {
                val t = line.trim()
                if (t.startsWith("vertex")) {
                    val p = t.split(Regex("\\s+"))
                    if (p.size >= 4) { positions += p[1].toFloat(); positions += p[2].toFloat(); positions += p[3].toFloat() }
                }
            }
        } else {
            if (bytes.size < 84) throw SceneLoadException("STL 文件不完整 / Truncated STL file")
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val count = b.getInt(80)
            var off = 84
            for (i in 0 until count) {
                if (off + 50 > bytes.size) break
                for (v in 0 until 3) for (c in 0 until 3) positions += b.getFloat(off + 12 + v * 12 + c * 4)
                off += 50
            }
        }
        val pos = positions.toFloatArray()
        val idx = IntArray(pos.size / 3) { it }
        val prim = MPrimitive(pos, idx).also { it.normals = flatNormals(pos, idx); it.material = defaultMaterial() }
        return singleNodeScene(name, MMesh(name).also { it.primitives.add(prim) })
    }

    // MARK: PLY

    fun loadPly(file: File): MScene = loadPly(file.readBytes(), file.nameWithoutExtension)

    fun loadPly(bytes: ByteArray, name: String): MScene {
        val headerEnd = indexOf(bytes, "end_header".toByteArray())
        if (headerEnd < 0) throw SceneLoadException("PLY 文件头损坏 / Bad PLY header")
        var dataStart = headerEnd + "end_header".length
        while (dataStart < bytes.size && bytes[dataStart] != '\n'.code.toByte()) dataStart++
        dataStart++
        val header = String(bytes, 0, headerEnd, Charsets.US_ASCII).lines()
        var format = "ascii"
        data class Prop(val name: String, val type: String, val listCount: String? = null)
        data class Elem(val name: String, val count: Int, val props: MutableList<Prop> = ArrayList())
        val elems = ArrayList<Elem>()
        for (l in header) {
            val p = l.trim().split(Regex("\\s+"))
            when (p.getOrNull(0)) {
                "format" -> format = p[1]
                "element" -> elems.add(Elem(p[1], p[2].toInt()))
                "property" -> if (p[1] == "list") elems.last().props.add(Prop(p[4], p[3], p[2])) else elems.last().props.add(Prop(p[2], p[1]))
            }
        }
        val positions = ArrayList<Float>()
        val normals = ArrayList<Float>()
        val colors = ArrayList<Float>()
        val indices = ArrayList<Int>()
        val order = if (format == "binary_big_endian") ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        val bb = ByteBuffer.wrap(bytes).order(order)
        var pos = dataStart
        val tokens = if (format == "ascii") String(bytes, dataStart, bytes.size - dataStart, Charsets.US_ASCII).split(Regex("\\s+")).filter { it.isNotEmpty() } else emptyList()
        var ti = 0
        fun read(type: String): Double {
            if (format == "ascii") return tokens[ti++].toDouble()
            return when (type) {
                "char", "int8" -> bb.get(pos).toDouble().also { pos += 1 }
                "uchar", "uint8" -> (bb.get(pos).toInt() and 0xFF).toDouble().also { pos += 1 }
                "short", "int16" -> bb.getShort(pos).toDouble().also { pos += 2 }
                "ushort", "uint16" -> (bb.getShort(pos).toInt() and 0xFFFF).toDouble().also { pos += 2 }
                "int", "int32" -> bb.getInt(pos).toDouble().also { pos += 4 }
                "uint", "uint32" -> (bb.getInt(pos).toLong() and 0xFFFFFFFFL).toDouble().also { pos += 4 }
                "float", "float32" -> bb.getFloat(pos).toDouble().also { pos += 4 }
                "double", "float64" -> bb.getDouble(pos).also { pos += 8 }
                else -> 0.0
            }
        }
        try {
            for (e in elems) {
                for (i in 0 until e.count) {
                    val values = HashMap<String, Double>()
                    for (p in e.props) {
                        if (p.listCount != null) {
                            val n = read(p.listCount).toInt()
                            val list = IntArray(n) { read(p.type).toInt() }
                            if (e.name == "face" && (p.name == "vertex_indices" || p.name == "vertex_index")) {
                                for (k in 1 until n - 1) { indices += list[0]; indices += list[k]; indices += list[k + 1] }
                            }
                        } else values[p.name] = read(p.type)
                    }
                    if (e.name == "vertex") {
                        positions += (values["x"] ?: 0.0).toFloat(); positions += (values["y"] ?: 0.0).toFloat(); positions += (values["z"] ?: 0.0).toFloat()
                        if (values.containsKey("nx")) { normals += values["nx"]!!.toFloat(); normals += values["ny"]!!.toFloat(); normals += values["nz"]!!.toFloat() }
                        if (values.containsKey("red")) {
                            val div = if (e.props.first { it.name == "red" }.type.contains("float")) 1f else 255f
                            colors += values["red"]!!.toFloat() / div; colors += values["green"]!!.toFloat() / div; colors += values["blue"]!!.toFloat() / div
                            colors += ((values["alpha"] ?: div.toDouble()).toFloat() / div)
                        }
                    }
                }
            }
        } catch (e: IndexOutOfBoundsException) {
            throw SceneLoadException("PLY 文件不完整 / Truncated PLY file", e)
        }
        val p = positions.toFloatArray()
        val idx = if (indices.isEmpty()) IntArray(0) else indices.toIntArray()
        if (idx.isEmpty()) throw SceneLoadException("PLY 里只有点云，没有面 / The PLY has points but no faces")
        val prim = MPrimitive(p, idx).also {
            it.normals = if (normals.size == p.size) normals.toFloatArray() else flatNormals(p, idx)
            if (colors.size == p.size / 3 * 4) it.colors = colors.toFloatArray()
            it.material = defaultMaterial()
        }
        return singleNodeScene(name, MMesh(name).also { it.primitives.add(prim) })
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..minOf(hay.size - needle.size, 65536)) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    // MARK: OBJ

    fun loadObj(file: File): MScene {
        val dir = file.absoluteFile.parentFile
        return loadObj(file.readText(), file.nameWithoutExtension) { name ->
            val f = File(dir, name.replace('\\', '/'))
            if (f.isFile) f.readBytes() else dir?.listFiles()?.firstOrNull { it.name.equals(name.substringAfterLast('/').substringAfterLast('\\'), true) }?.readBytes()
        }
    }

    fun loadObj(text: String, name: String, resolve: (String) -> ByteArray?): MScene {
        val v = ArrayList<Float>(); val vt = ArrayList<Float>(); val vn = ArrayList<Float>()
        val materials = HashMap<String, MMaterial>()
        val default = defaultMaterial()

        class Group(val material: MMaterial) {
            val pos = ArrayList<Float>(); val uv = ArrayList<Float>(); val nrm = ArrayList<Float>()
            val map = HashMap<String, Int>()
            val idx = ArrayList<Int>()
            var hasUv = false; var hasNormal = false
        }
        val groups = LinkedHashMap<MMaterial, Group>()
        var current = groups.getOrPut(default) { Group(default) }

        fun parseMtl(bytes: ByteArray) {
            var m: MMaterial? = null
            for (raw in bytes.toString(Charsets.UTF_8).lineSequence()) {
                val l = raw.trim()
                if (l.isEmpty() || l.startsWith("#")) continue
                val key = l.substringBefore(' ').trim()
                val rest = l.substringAfter(' ', "").trim()
                val nums = rest.split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
                when (key) {
                    "newmtl" -> { m = MMaterial(rest).also { it.metallic = 0f; it.roughness = 0.6f }; materials[rest] = m!! }
                    "Kd" -> if (nums.size >= 3) m?.baseColor = floatArrayOf(nums[0], nums[1], nums[2], m?.baseColor?.get(3) ?: 1f)
                    "d" -> nums.firstOrNull()?.let { a -> m?.let { it.baseColor[3] = a; if (a < 0.999f) it.alphaMode = AlphaMode.BLEND } }
                    "Tr" -> nums.firstOrNull()?.let { t -> m?.let { it.baseColor[3] = 1 - t; if (t > 0.001f) it.alphaMode = AlphaMode.BLEND } }
                    "Ke" -> if (nums.size >= 3) m?.emissive = Vec3(nums[0], nums[1], nums[2])
                    "Pr" -> nums.firstOrNull()?.let { m?.roughness = it }
                    "Pm" -> nums.firstOrNull()?.let { m?.metallic = it }
                    "map_Kd", "map_Bump", "bump", "norm", "map_Ke" -> {
                        val path = rest.split(Regex("\\s+")).last()
                        val bytesImg = resolve(path) ?: continue
                        val mime = ImageInfo.mimeType(bytesImg) ?: continue
                        val ref = MTextureRef(MImage(bytesImg, mime, path.substringAfterLast('/')))
                        when (key) {
                            "map_Kd" -> m?.baseColorTexture = ref
                            "map_Ke" -> { m?.emissiveTexture = ref; m?.emissive = Vec3(1f) }
                            else -> m?.normalTexture = ref
                        }
                    }
                }
            }
        }

        for (raw in text.lineSequence()) {
            val l = raw.trim()
            if (l.isEmpty() || l.startsWith("#")) continue
            val parts = l.split(Regex("\\s+"))
            when (parts[0]) {
                "v" -> { v += parts[1].toFloat(); v += parts[2].toFloat(); v += parts[3].toFloat() }
                "vt" -> { vt += parts[1].toFloat(); vt += 1f - (parts.getOrNull(2)?.toFloat() ?: 0f) }
                "vn" -> { vn += parts[1].toFloat(); vn += parts[2].toFloat(); vn += parts[3].toFloat() }
                "mtllib" -> resolve(l.substringAfter(' ').trim())?.let { parseMtl(it) }
                "usemtl" -> {
                    val mat = materials[l.substringAfter(' ').trim()] ?: default
                    current = groups.getOrPut(mat) { Group(mat) }
                }
                "f" -> {
                    val corners = parts.drop(1).map { c ->
                        current.map.getOrPut(c) {
                            val s = c.split('/')
                            fun ix(str: String?, n: Int) = str?.toIntOrNull()?.let { if (it < 0) n + it else it - 1 }
                            val pi = ix(s.getOrNull(0), v.size / 3) ?: 0
                            val ti = ix(s.getOrNull(1), vt.size / 2)
                            val ni = ix(s.getOrNull(2), vn.size / 3)
                            current.pos += v.getOrElse(pi * 3) { 0f }; current.pos += v.getOrElse(pi * 3 + 1) { 0f }; current.pos += v.getOrElse(pi * 3 + 2) { 0f }
                            if (ti != null) { current.uv += vt.getOrElse(ti * 2) { 0f }; current.uv += vt.getOrElse(ti * 2 + 1) { 0f }; current.hasUv = true } else { current.uv += 0f; current.uv += 0f }
                            if (ni != null) { current.nrm += vn.getOrElse(ni * 3) { 0f }; current.nrm += vn.getOrElse(ni * 3 + 1) { 0f }; current.nrm += vn.getOrElse(ni * 3 + 2) { 0f }; current.hasNormal = true } else { current.nrm += 0f; current.nrm += 0f; current.nrm += 0f }
                            current.pos.size / 3 - 1
                        }
                    }
                    for (k in 1 until corners.size - 1) { current.idx += corners[0]; current.idx += corners[k]; current.idx += corners[k + 1] }
                }
            }
        }
        val mesh = MMesh(name)
        for (g in groups.values) {
            if (g.idx.isEmpty()) continue
            val p = g.pos.toFloatArray()
            val idx = g.idx.toIntArray()
            mesh.primitives.add(MPrimitive(p, idx).also {
                it.normals = if (g.hasNormal) g.nrm.toFloatArray() else flatNormals(p, idx)
                if (g.hasUv) it.uv0 = g.uv.toFloatArray()
                it.material = g.material
            })
        }
        return singleNodeScene(name, mesh)
    }
}
