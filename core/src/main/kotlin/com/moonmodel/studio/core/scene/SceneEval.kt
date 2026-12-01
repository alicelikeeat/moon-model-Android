package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Quat
import com.moonmodel.studio.core.math.Vec3

/** 场景的世界包围盒（对应 iOS SceneQuery.worldBounds）。 */
data class Bounds(val min: Vec3, val max: Vec3) {
    val size: Vec3 get() = max - min
    val center: Vec3 get() = (min + max) / 2f
}

/** 动画采样、蒙皮点、包围盒。 */
object SceneEval {
    /** 节点的静止 TRS（动画播放前），用于恢复。 */
    data class Trs(val t: Vec3, val r: Quat, val s: Vec3)

    fun captureRest(scene: MScene): Map<MNode, Trs> = scene.allNodes().associateWith { Trs(it.translation, it.rotation, it.scale) }

    fun restore(rest: Map<MNode, Trs>) {
        for ((n, trs) in rest) { n.translation = trs.t; n.rotation = trs.r; n.scale = trs.s }
    }

    private fun findKey(times: FloatArray, t: Float): Int {
        // 返回 i 使 times[i] <= t < times[i+1]
        var lo = 0
        var hi = times.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (times[mid] <= t) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun value(c: MChannel, key: Int, comps: Int): FloatArray {
        val stride = if (c.interpolation == Interpolation.CUBICSPLINE) comps * 3 else comps
        val off = key * stride + (if (c.interpolation == Interpolation.CUBICSPLINE) comps else 0)
        return FloatArray(comps) { c.values.getOrElse(off + it) { 0f } }
    }

    /** 采样一个通道（平移 / 缩放返回 3 个数，旋转返回四元数 4 个数）。 */
    fun sample(c: MChannel, time: Float): FloatArray? {
        val comps = c.components
        if (comps == 0 || c.times.isEmpty()) return null
        if (time <= c.times.first()) return value(c, 0, comps)
        if (time >= c.times.last()) return value(c, c.times.size - 1, comps)
        val i = findKey(c.times, time)
        val a = value(c, i, comps)
        if (c.interpolation == Interpolation.STEP) return a
        val b = value(c, i + 1, comps)
        val t0 = c.times[i]
        val t1 = c.times[i + 1]
        val k = if (t1 > t0) (time - t0) / (t1 - t0) else 0f
        return if (c.path == AnimPath.ROTATION) {
            val q = Quat(a[0], a[1], a[2], a[3]).slerp(Quat(b[0], b[1], b[2], b[3]), k)
            floatArrayOf(q.x, q.y, q.z, q.w)
        } else {
            FloatArray(comps) { a[it] + (b[it] - a[it]) * k }
        }
    }

    /** 把动画在 time 时刻的姿态写进节点。 */
    fun apply(anim: MAnimation, time: Float) {
        for (c in anim.channels) {
            val v = sample(c, time) ?: continue
            when (c.path) {
                AnimPath.TRANSLATION -> c.node.translation = Vec3(v[0], v[1], v[2])
                AnimPath.SCALE -> c.node.scale = Vec3(v[0], v[1], v[2])
                AnimPath.ROTATION -> c.node.rotation = Quat(v[0], v[1], v[2], v[3]).normalized()
                AnimPath.WEIGHTS -> Unit
            }
        }
    }

    /** 蒙皮网格的世界坐标采样点：Σ w · jointWorld · inverseBind · v（与渲染一致）。 */
    fun skinnedPoints(node: MNode, maxSamples: Int = 6000, worldCache: MutableMap<MNode, Mat4>? = null): List<Vec3> {
        val skin = node.skin ?: return emptyList()
        val mesh = node.mesh ?: return emptyList()
        val cache = worldCache ?: HashMap()
        val jointMats = skin.joints.mapIndexed { i, j -> cache.getOrPut(j) { j.worldMatrix } * skin.ibm(i) }
        val out = ArrayList<Vec3>()
        for (p in mesh.primitives) {
            val joints = p.joints ?: continue
            val weights = p.weights ?: continue
            val n = p.vertexCount
            val stride = maxOf(1, n / maxSamples)
            var i = 0
            while (i < n) {
                val v = p.position(i)
                var acc = Vec3.ZERO
                var wsum = 0f
                for (k in 0 until 4) {
                    val w = weights[i * 4 + k]
                    if (w <= 0f) continue
                    val j = joints[i * 4 + k]
                    if (j < 0 || j >= jointMats.size) continue
                    acc += jointMats[j].transformPoint(v) * w
                    wsum += w
                }
                if (wsum > 1e-6f) out.add(acc / wsum)
                i += stride
            }
        }
        return out
    }

    fun localBounds(mesh: MMesh): Bounds? {
        var lo = Vec3(Float.MAX_VALUE)
        var hi = Vec3(-Float.MAX_VALUE)
        var found = false
        for (p in mesh.primitives) {
            val a = p.positions
            var i = 0
            while (i + 2 < a.size) {
                lo = Vec3(minOf(lo.x, a[i]), minOf(lo.y, a[i + 1]), minOf(lo.z, a[i + 2]))
                hi = Vec3(maxOf(hi.x, a[i]), maxOf(hi.y, a[i + 1]), maxOf(hi.z, a[i + 2]))
                found = true
                i += 3
            }
        }
        return if (found) Bounds(lo, hi) else null
    }

    fun worldBounds(scene: MScene): Bounds? = worldBounds(scene.meshNodes().filter { !it.hiddenInTree() })

    fun worldBounds(subtree: MNode): Bounds? = worldBounds(ArrayList<MNode>().also { subtree.collect(it) }.filter { it.mesh != null })

    fun worldBounds(nodes: List<MNode>): Bounds? {
        var lo = Vec3(Float.MAX_VALUE)
        var hi = Vec3(-Float.MAX_VALUE)
        var found = false
        val cache = HashMap<MNode, Mat4>()
        for (node in nodes) {
            if (node.skin != null) {
                val pts = skinnedPoints(node, worldCache = cache)
                if (pts.isNotEmpty()) {
                    for (p in pts) { lo = Vec3.min(lo, p); hi = Vec3.max(hi, p) }
                    found = true
                    continue
                }
            }
            val b = localBounds(node.mesh ?: continue) ?: continue
            val m = cache.getOrPut(node) { node.worldMatrix }
            for (i in 0 until 8) {
                val corner = Vec3(if (i and 1 == 0) b.min.x else b.max.x, if (i and 2 == 0) b.min.y else b.max.y, if (i and 4 == 0) b.min.z else b.max.z)
                val p = m.transformPoint(corner)
                lo = Vec3.min(lo, p); hi = Vec3.max(hi, p)
                found = true
            }
        }
        return if (found) Bounds(lo, hi) else null
    }
}

fun MNode.hiddenInTree(): Boolean {
    var n: MNode? = this
    while (n != null) { if (n.hidden) return true; n = n.parent }
    return false
}
