package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.nativebridge.MoonNative
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * FBX 导入：ufbx + moon_fbx.c（与 iOS 版同一份 C 代码）在 native 层把 FBX 转成扁平数组，
 * 这里按 iOS MoonFBXImporter.m 的规则组装成 MScene（之后可直接导出 glTF / 交给 Filament）。
 */
object FbxLoader {
    fun load(file: File): MScene {
        val blob = try {
            MoonNative.fbxLoad(file.absolutePath)
        } catch (e: IllegalStateException) {
            throw SceneLoadException("FBX 解析失败：${e.message} / FBX parse failed: ${e.message}", e)
        }
        return fromBlob(blob, file.nameWithoutExtension, TextureResolver(file.absoluteFile.parentFile))
    }

    /** 贴图查找：嵌入内容 → 原路径 → 相对模型目录 → 同名文件（模型目录和上一级）。 */
    class TextureResolver(private val directory: File?) {
        private val byName = HashMap<String, File>()
        private val cache = HashMap<String, MImage?>()

        init {
            val roots = ArrayList<File>()
            directory?.let { roots.add(it) }
            val parent = directory?.parentFile
            if (parent != null && parent.name != "Models" && parent.absolutePath != directory.absolutePath) roots.add(parent)
            for (root in roots) {
                var visited = 0
                for (f in root.walkTopDown().onEnter { !it.name.startsWith(".") }) {
                    if (++visited > 5000) break
                    if (f.isFile && !f.name.startsWith(".")) byName.putIfAbsent(f.name.lowercase(), f)
                }
            }
        }

        fun image(path: String?, data: ByteArray?): MImage? {
            if (data != null && data.isNotEmpty()) {
                val key = "blob:${data.size}:${data.contentHashCode()}"
                cache[key]?.let { return it }
                val mime = ImageInfo.mimeType(data)
                if (mime != null && mime != "image/gif" && mime != "image/bmp") {
                    return MImage(data, mime, path?.substringAfterLast('/')?.substringAfterLast('\\') ?: "embedded").also { cache[key] = it }
                }
            }
            if (path.isNullOrEmpty()) return null
            if (cache.containsKey(path)) return cache[path]
            val normalized = path.replace('\\', '/')
            val candidates = ArrayList<File>()
            if (normalized.startsWith("/")) candidates.add(File(normalized))
            directory?.let { candidates.add(File(it, normalized)) }
            byName[normalized.substringAfterLast('/').lowercase()]?.let { candidates.add(it) }
            for (f in candidates) {
                if (!f.isFile) continue
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                val mime = ImageInfo.mimeType(bytes) ?: continue
                if (mime == "image/gif" || mime == "image/bmp") continue
                return MImage(bytes, mime, f.name).also { cache[path] = it }
            }
            cache[path] = null
            return null
        }
    }

    private class Reader(bytes: ByteArray) {
        val b: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun i32() = b.int
        fun u8() = b.get().toInt() and 0xFF
        fun f32() = b.float
        fun f64() = b.double
        fun floats(n: Int) = FloatArray(n) { b.float }
        fun ints(n: Int) = IntArray(n) { b.int }
        fun str(): String { val n = b.int; val a = ByteArray(n); b.get(a); return a.toString(Charsets.UTF_8) }
        fun bytes(n: Int): ByteArray { val a = ByteArray(n); b.get(a); return a }
    }

    fun fromBlob(blob: ByteArray, name: String, resolver: TextureResolver): MScene {
        val r = Reader(blob)
        require(String(r.bytes(4), Charsets.US_ASCII) == "MFB1") { "bad FBX blob" }
        val scene = MScene()
        scene.name = name
        val container = MNode(name)
        scene.addRoot(container)

        // 节点
        val nodeCount = r.i32()
        val nodes = ArrayList<MNode>(nodeCount)
        val parents = IntArray(nodeCount)
        for (i in 0 until nodeCount) {
            val n = MNode(r.str().ifEmpty { "Node $i" })
            parents[i] = r.i32()
            val t = r.floats(3); val q = r.floats(4); val s = r.floats(3)
            n.translation = Vec3(t[0], t[1], t[2]); n.rotation = Quat(q[0], q[1], q[2], q[3]).normalized(); n.scale = Vec3(s[0], s[1], s[2])
            n.isJoint = r.u8() == 1
            nodes.add(n)
        }
        for (i in 0 until nodeCount) {
            val p = parents[i]
            if (p in 0 until nodeCount && p != i) nodes[p].addChild(nodes[i]) else container.addChild(nodes[i])
        }

        // 材质
        val materialCount = r.i32()
        val materials = ArrayList<MMaterial>(materialCount)
        for (i in 0 until materialCount) {
            val m = MMaterial(r.str().ifEmpty { "Material $i" })
            val base = r.floats(4)
            val metallic = r.f32()
            val roughness = r.f32()
            val emission = r.floats(3)
            fun tex(): MImage? {
                val path = r.str().ifEmpty { null }
                val size = r.i32()
                val data = if (size > 0) r.bytes(size) else null
                return resolver.image(path, data)
            }
            val baseImage = tex(); val normal = tex(); tex(); tex(); val emissionImage = tex()   // 粗糙度 / 金属度贴图：用数值
            m.metallic = metallic
            m.roughness = roughness
            if (baseImage != null) {
                m.baseColorTexture = MTextureRef(baseImage)
                val tinted = base[0] < 0.99f || base[1] < 0.99f || base[2] < 0.99f
                m.baseColor = if (tinted && base[0] + base[1] + base[2] > 0.05f) floatArrayOf(base[0], base[1], base[2], base[3]) else floatArrayOf(1f, 1f, 1f, base[3])
            } else {
                m.baseColor = floatArrayOf(base[0], base[1], base[2], base[3])
            }
            normal?.let { m.normalTexture = MTextureRef(it) }
            if (emissionImage != null) {
                m.emissiveTexture = MTextureRef(emissionImage); m.emissive = Vec3(1f)
            } else if (emission.sum() > 0.001f) {
                m.emissive = Vec3(emission[0].coerceAtMost(1f), emission[1].coerceAtMost(1f), emission[2].coerceAtMost(1f))
            }
            if (base[3] < 0.999f) m.alphaMode = AlphaMode.BLEND
            materials.add(m)
        }

        // 网格
        val meshCount = r.i32()
        for (i in 0 until meshCount) {
            val meshName = r.str().ifEmpty { "Mesh" }
            val nodeIndex = r.i32()
            val skinned = r.u8() == 1
            val vc = r.i32()
            val positions = r.floats(vc * 3)
            val normals = r.floats(vc * 3)
            val uvs = if (r.u8() == 1) r.floats(vc * 2) else null
            var joints: IntArray? = null
            var weights: FloatArray? = null
            var boneNodes = IntArray(0)
            var ibm = FloatArray(0)
            if (skinned) {
                joints = r.ints(vc * 4)
                weights = r.floats(vc * 4)
                val bc = r.i32()
                boneNodes = r.ints(bc)
                ibm = r.floats(bc * 16)
            }
            val mesh = MMesh(meshName)
            val partCount = r.i32()
            for (p in 0 until partCount) {
                val mi = r.i32()
                val ic = r.i32()
                val idx = r.ints(ic)
                if (ic < 3) continue
                val prim = MPrimitive(positions, idx)
                prim.normals = normals
                prim.uv0 = uvs
                prim.joints = joints
                prim.weights = weights
                prim.material = materials.getOrNull(mi) ?: materials.lastOrNull()
                mesh.primitives.add(prim)
            }
            if (mesh.primitives.isEmpty()) continue
            if (skinned) {
                val meshNode = MNode(meshName)
                meshNode.mesh = mesh
                val skin = MSkin(meshName)
                skin.joints = boneNodes.map { nodes.getOrNull(it) ?: container }.toMutableList()
                skin.joints.forEach { it.isJoint = true }
                skin.inverseBind = ibm
                skin.skeleton = container
                meshNode.skin = skin
                container.addChild(meshNode)
            } else {
                val owner = nodes.getOrNull(nodeIndex) ?: container
                if (owner.mesh != null) {
                    owner.addChild(MNode(meshName).also { it.mesh = mesh })
                } else {
                    owner.mesh = mesh
                }
            }
        }

        // 动画：每个 anim stack 一段，按节点生成位置 / 旋转 / 缩放关键帧
        val animCount = r.i32()
        for (a in 0 until animCount) {
            val animName = r.str().ifEmpty { "Take ${a + 1}" }
            val duration = r.f64()
            r.f64() // fps
            val frames = r.i32()
            val tracks = r.i32()
            val trackNodes = r.ints(tracks)
            val tr = r.floats(tracks * frames * 3)
            val ro = r.floats(tracks * frames * 4)
            val sc = r.floats(tracks * frames * 3)
            if (frames < 2 || duration <= 0) continue
            val times = FloatArray(frames) { (duration * it / (frames - 1)).toFloat() }
            val anim = MAnimation(animName)
            for (t in 0 until tracks) {
                val node = nodes.getOrNull(trackNodes[t]) ?: continue
                anim.channels.add(MChannel(node, AnimPath.TRANSLATION, times, tr.copyOfRange(t * frames * 3, (t + 1) * frames * 3)))
                anim.channels.add(MChannel(node, AnimPath.ROTATION, times, ro.copyOfRange(t * frames * 4, (t + 1) * frames * 4)))
                anim.channels.add(MChannel(node, AnimPath.SCALE, times, sc.copyOfRange(t * frames * 3, (t + 1) * frames * 3)))
            }
            if (anim.channels.isNotEmpty()) scene.animations.add(anim)
        }
        return scene
    }
}
