package com.moonmodel.studio.core.scene

import com.moonmodel.studio.core.math.Mat4
import com.moonmodel.studio.core.math.Vec3
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * 软件光栅化缩略图（不依赖 GPU，后台线程可用，JVM 测试也能跑）：
 * 蒙皮网格按当前骨骼姿态变形，Lambert 着色，颜色取材质基础色。
 */
object Thumbnailer {
    const val BACKGROUND = 0xFF171A24.toInt()   // 与 iOS 版缩略图背景 (0.09, 0.10, 0.14) 相同

    fun render(scene: MScene, width: Int = 256, height: Int = 256, yaw: Float = 0.6f, pitch: Float = 0.35f): IntArray {
        val px = IntArray(width * height) { BACKGROUND }
        val depth = FloatArray(width * height) { -Float.MAX_VALUE }   // 相机在 +Z，z 越大越近
        val tris = ArrayList<FloatArray>()   // 9 个坐标 + rgb
        val cache = HashMap<MNode, Mat4>()
        for (node in scene.meshNodes()) {
            if (node.hiddenInTree()) continue
            val mesh = node.mesh!!
            val skin = node.skin
            val joints = skin?.joints?.mapIndexed { i, j -> cache.getOrPut(j) { j.worldMatrix } * skin.ibm(i) }
            val world = cache.getOrPut(node) { node.worldMatrix }
            for (p in mesh.primitives) {
                if (p.mode != PrimitiveMode.TRIANGLES) continue
                val n = p.vertexCount
                val wp = FloatArray(n * 3)
                for (i in 0 until n) {
                    val v = p.position(i)
                    var out: Vec3? = null
                    if (joints != null && p.joints != null && p.weights != null) {
                        var acc = Vec3.ZERO
                        var ws = 0f
                        for (k in 0 until 4) {
                            val w = p.weights!![i * 4 + k]
                            val j = p.joints!![i * 4 + k]
                            if (w > 0 && j in joints.indices) { acc += joints[j].transformPoint(v) * w; ws += w }
                        }
                        if (ws > 1e-6f) out = acc / ws
                    }
                    val o = out ?: world.transformPoint(v)
                    wp[i * 3] = o.x; wp[i * 3 + 1] = o.y; wp[i * 3 + 2] = o.z
                }
                val c = p.material?.baseColor ?: floatArrayOf(0.8f, 0.8f, 0.8f, 1f)
                val idx = p.indices
                var t = 0
                while (t + 2 < idx.size) {
                    val a = idx[t]; val b = idx[t + 1]; val d = idx[t + 2]
                    if (a < n && b < n && d < n) {
                        tris.add(floatArrayOf(wp[a * 3], wp[a * 3 + 1], wp[a * 3 + 2], wp[b * 3], wp[b * 3 + 1], wp[b * 3 + 2],
                            wp[d * 3], wp[d * 3 + 1], wp[d * 3 + 2], c[0], c[1], c[2]))
                    }
                    t += 3
                }
            }
        }
        if (tris.isEmpty()) return px
        var lo = Vec3(Float.MAX_VALUE); var hi = Vec3(-Float.MAX_VALUE)
        for (tr in tris) for (k in 0 until 3) {
            val v = Vec3(tr[k * 3], tr[k * 3 + 1], tr[k * 3 + 2]); lo = Vec3.min(lo, v); hi = Vec3.max(hi, v)
        }
        val center = (lo + hi) / 2f
        // 相机：绕 Y 旋转 yaw、俯视 pitch 的正交投影
        val cy = cos(yaw); val sy = sin(yaw); val cp = cos(pitch); val sp = sin(pitch)
        fun view(x: Float, y: Float, z: Float): Vec3 {
            val dx = x - center.x; val dy = y - center.y; val dz = z - center.z
            val rx = cy * dx - sy * dz
            val rz = sy * dx + cy * dz
            val ry2 = cp * dy - sp * rz
            val rz2 = sp * dy + cp * rz
            return Vec3(rx, ry2, rz2)
        }
        val projected = tris.map { tr -> Array(3) { k -> view(tr[k * 3], tr[k * 3 + 1], tr[k * 3 + 2]) } }
        var extent = 1e-6f
        for (tr in projected) for (v in tr) extent = max(extent, max(kotlin.math.abs(v.x), kotlin.math.abs(v.y)))
        val scale = 0.44f * min(width, height) / extent
        val light = Vec3(-0.4f, 0.8f, 0.6f).normalized()
        for ((ti, tr) in projected.withIndex()) {
            val sx = FloatArray(3) { width / 2f + tr[it].x * scale }
            val syy = FloatArray(3) { height / 2f - tr[it].y * scale }
            val n = (tr[1] - tr[0]).cross(tr[2] - tr[0]).normalized()
            val lambert = 0.35f + 0.65f * kotlin.math.abs(n.dot(light))
            val col = tris[ti]
            val r = (col[9] * lambert * 255).toInt().coerceIn(0, 255)
            val g = (col[10] * lambert * 255).toInt().coerceIn(0, 255)
            val b = (col[11] * lambert * 255).toInt().coerceIn(0, 255)
            val argb = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            val minX = max(0, sx.min().toInt()); val maxX = min(width - 1, sx.max().toInt() + 1)
            val minY = max(0, syy.min().toInt()); val maxY = min(height - 1, syy.max().toInt() + 1)
            val area = (sx[1] - sx[0]) * (syy[2] - syy[0]) - (sx[2] - sx[0]) * (syy[1] - syy[0])
            if (kotlin.math.abs(area) < 1e-6f) continue
            for (y in minY..maxY) for (x in minX..maxX) {
                val fx = x + 0.5f; val fy = y + 0.5f
                val w0 = ((sx[1] - fx) * (syy[2] - fy) - (sx[2] - fx) * (syy[1] - fy)) / area
                val w1 = ((sx[2] - fx) * (syy[0] - fy) - (sx[0] - fx) * (syy[2] - fy)) / area
                val w2 = 1 - w0 - w1
                if (w0 < 0 || w1 < 0 || w2 < 0) continue
                val z = w0 * tr[0].z + w1 * tr[1].z + w2 * tr[2].z
                val i = y * width + x
                if (z > depth[i]) { depth[i] = z; px[i] = argb }
            }
        }
        return px
    }

    /** 非背景像素的比例（测试用：确认模型确实画在画面里）。 */
    fun coverage(px: IntArray): Double = px.count { it != BACKGROUND }.toDouble() / px.size
}
