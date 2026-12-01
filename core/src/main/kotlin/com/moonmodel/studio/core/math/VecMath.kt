package com.moonmodel.studio.core.math

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 3 分量 Float 向量（对应 Swift SIMD3<Float>）。 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    constructor(v: Float) : this(v, v, v)

    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    operator fun div(s: Float) = Vec3(x / s, y / s, z / s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    operator fun get(i: Int): Float = when (i) { 0 -> x; 1 -> y; else -> z }

    fun with(i: Int, v: Float): Vec3 = when (i) { 0 -> copy(x = v); 1 -> copy(y = v); else -> copy(z = v) }
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length(): Float = sqrt(dot(this))
    fun normalized(): Vec3 { val l = length(); return if (l > 0f) this / l else this }
    fun distance(o: Vec3) = (this - o).length()
    fun isFinite() = x.isFinite() && y.isFinite() && z.isFinite()
    fun maxAbs() = max(abs(x), max(abs(y), abs(z)))
    fun clamp(lo: Float, hi: Float) = Vec3(x.coerceIn(lo, hi), y.coerceIn(lo, hi), z.coerceIn(lo, hi))
    fun toList() = listOf(x, y, z)

    /** 与 SIMD 相同的数值比较（-0 == 0）。 */
    override fun equals(other: Any?): Boolean = other is Vec3 && x == other.x && y == other.y && z == other.z
    override fun hashCode(): Int = ((x + 0f).hashCode() * 31 + (y + 0f).hashCode()) * 31 + (z + 0f).hashCode()
    fun toArray() = floatArrayOf(x, y, z)

    /** simd_mix(a, b, t) */
    fun mix(o: Vec3, t: Float) = Vec3(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t)

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
        fun min(a: Vec3, b: Vec3) = Vec3(kotlin.math.min(a.x, b.x), kotlin.math.min(a.y, b.y), kotlin.math.min(a.z, b.z))
        fun max(a: Vec3, b: Vec3) = Vec3(kotlin.math.max(a.x, b.x), kotlin.math.max(a.y, b.y), kotlin.math.max(a.z, b.z))
    }
}

/** 单位四元数（x, y, z 为虚部，w 为实部），乘法与 simd_quatf 相同。 */
data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {
    operator fun times(o: Quat) = Quat(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z,
    )

    val inverse: Quat get() { val n = x * x + y * y + z * z + w * w; return Quat(-x / n, -y / n, -z / n, w / n) }
    fun normalized(): Quat { val l = sqrt(x * x + y * y + z * z + w * w); return if (l > 0f) Quat(x / l, y / l, z / l, w / l) else IDENTITY }
    fun dot(o: Quat) = x * o.x + y * o.y + z * o.z + w * o.w
    operator fun unaryMinus() = Quat(-x, -y, -z, -w)

    /** 旋转向量：q * v * q⁻¹ */
    fun act(v: Vec3): Vec3 {
        val u = Vec3(x, y, z)
        val t = u.cross(v) * 2f
        return v + t * w + u.cross(t)
    }

    val angle: Float get() = 2f * atan2(Vec3(x, y, z).length(), w)
    val axis: Vec3 get() { val v = Vec3(x, y, z); val l = v.length(); return if (l > 1e-8f) v / l else Vec3(1f, 0f, 0f) }

    fun toMat3(): Mat3 {
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z
        return Mat3(
            floatArrayOf(
                1 - 2 * (yy + zz), 2 * (xy + wz), 2 * (xz - wy),
                2 * (xy - wz), 1 - 2 * (xx + zz), 2 * (yz + wx),
                2 * (xz + wy), 2 * (yz - wx), 1 - 2 * (xx + yy),
            ),
        )
    }

    /** 球面插值（最短路径）。 */
    fun slerp(o: Quat, t: Float): Quat {
        var b = o
        var d = dot(o)
        if (d < 0) { b = -o; d = -d }
        if (d > 0.9995f) {
            return Quat(x + (b.x - x) * t, y + (b.y - y) * t, z + (b.z - z) * t, w + (b.w - w) * t).normalized()
        }
        val th = acos(d.coerceIn(-1f, 1f))
        val s = sin(th)
        val a = sin((1 - t) * th) / s
        val c = sin(t * th) / s
        return Quat(x * a + b.x * c, y * a + b.y * c, z * a + b.z * c, w * a + b.w * c)
    }

    companion object {
        val IDENTITY = Quat(0f, 0f, 0f, 1f)

        /** simd_quatf(angle:axis:) */
        fun axisAngle(angle: Float, axis: Vec3): Quat {
            val a = axis.normalized()
            val s = sin(angle / 2)
            return Quat(a.x * s, a.y * s, a.z * s, cos(angle / 2))
        }

        /** simd_quatf(from:to:)：把单位向量 a 转到 b 的最短旋转。 */
        fun fromTo(a: Vec3, b: Vec3): Quat {
            val u = a.normalized()
            val v = b.normalized()
            val d = u.dot(v)
            if (d < -0.999999f) {
                // 反向：绕任意垂直轴转 180°
                var axis = Vec3(1f, 0f, 0f).cross(u)
                if (axis.length() < 1e-6f) axis = Vec3(0f, 1f, 0f).cross(u)
                return axisAngle(Math.PI.toFloat(), axis.normalized())
            }
            val c = u.cross(v)
            return Quat(c.x, c.y, c.z, 1f + d).normalized()
        }

        /** 由旋转矩阵（列主序）得到四元数。 */
        fun fromMat3(m: Mat3): Quat {
            val m00 = m[0, 0]; val m11 = m[1, 1]; val m22 = m[2, 2]
            val tr = m00 + m11 + m22
            return if (tr > 0) {
                val s = sqrt(tr + 1f) * 2
                Quat((m[2, 1] - m[1, 2]) / s, (m[0, 2] - m[2, 0]) / s, (m[1, 0] - m[0, 1]) / s, 0.25f * s)
            } else if (m00 > m11 && m00 > m22) {
                val s = sqrt(1f + m00 - m11 - m22) * 2
                Quat(0.25f * s, (m[0, 1] + m[1, 0]) / s, (m[0, 2] + m[2, 0]) / s, (m[2, 1] - m[1, 2]) / s)
            } else if (m11 > m22) {
                val s = sqrt(1f + m11 - m00 - m22) * 2
                Quat((m[0, 1] + m[1, 0]) / s, 0.25f * s, (m[1, 2] + m[2, 1]) / s, (m[0, 2] - m[2, 0]) / s)
            } else {
                val s = sqrt(1f + m22 - m00 - m11) * 2
                Quat((m[0, 2] + m[2, 0]) / s, (m[1, 2] + m[2, 1]) / s, 0.25f * s, (m[1, 0] - m[0, 1]) / s)
            }.normalized()
        }
    }
}

/** 3×3 矩阵，列主序存储（m[row, col]）。 */
class Mat3(val m: FloatArray) {
    operator fun get(row: Int, col: Int) = m[col * 3 + row]
    operator fun times(v: Vec3) = Vec3(
        this[0, 0] * v.x + this[0, 1] * v.y + this[0, 2] * v.z,
        this[1, 0] * v.x + this[1, 1] * v.y + this[1, 2] * v.z,
        this[2, 0] * v.x + this[2, 1] * v.y + this[2, 2] * v.z,
    )

    companion object {
        fun columns(a: Vec3, b: Vec3, c: Vec3) = Mat3(floatArrayOf(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z))
        fun rows(a: Vec3, b: Vec3, c: Vec3) = Mat3(floatArrayOf(a.x, b.x, c.x, a.y, b.y, c.y, a.z, b.z, c.z))
    }
}

/** 4×4 仿射矩阵，列主序（与 glTF 相同）。 */
class Mat4(val m: FloatArray = identityArray()) {
    operator fun get(row: Int, col: Int) = m[col * 4 + row]

    operator fun times(o: Mat4): Mat4 {
        val r = FloatArray(16)
        for (c in 0 until 4) for (rr in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += this[rr, k] * o[k, c]
            r[c * 4 + rr] = s
        }
        return Mat4(r)
    }

    fun transformPoint(v: Vec3) = Vec3(
        this[0, 0] * v.x + this[0, 1] * v.y + this[0, 2] * v.z + this[0, 3],
        this[1, 0] * v.x + this[1, 1] * v.y + this[1, 2] * v.z + this[1, 3],
        this[2, 0] * v.x + this[2, 1] * v.y + this[2, 2] * v.z + this[2, 3],
    )

    fun transformDirection(v: Vec3) = Vec3(
        this[0, 0] * v.x + this[0, 1] * v.y + this[0, 2] * v.z,
        this[1, 0] * v.x + this[1, 1] * v.y + this[1, 2] * v.z,
        this[2, 0] * v.x + this[2, 1] * v.y + this[2, 2] * v.z,
    )

    val translation: Vec3 get() = Vec3(m[12], m[13], m[14])

    /** 一般 4×4 求逆（仿射矩阵足够稳定）。 */
    fun inverse(): Mat4 {
        val a = m
        val inv = FloatArray(16)
        inv[0] = a[5] * a[10] * a[15] - a[5] * a[11] * a[14] - a[9] * a[6] * a[15] + a[9] * a[7] * a[14] + a[13] * a[6] * a[11] - a[13] * a[7] * a[10]
        inv[4] = -a[4] * a[10] * a[15] + a[4] * a[11] * a[14] + a[8] * a[6] * a[15] - a[8] * a[7] * a[14] - a[12] * a[6] * a[11] + a[12] * a[7] * a[10]
        inv[8] = a[4] * a[9] * a[15] - a[4] * a[11] * a[13] - a[8] * a[5] * a[15] + a[8] * a[7] * a[13] + a[12] * a[5] * a[11] - a[12] * a[7] * a[9]
        inv[12] = -a[4] * a[9] * a[14] + a[4] * a[10] * a[13] + a[8] * a[5] * a[14] - a[8] * a[6] * a[13] - a[12] * a[5] * a[10] + a[12] * a[6] * a[9]
        inv[1] = -a[1] * a[10] * a[15] + a[1] * a[11] * a[14] + a[9] * a[2] * a[15] - a[9] * a[3] * a[14] - a[13] * a[2] * a[11] + a[13] * a[3] * a[10]
        inv[5] = a[0] * a[10] * a[15] - a[0] * a[11] * a[14] - a[8] * a[2] * a[15] + a[8] * a[3] * a[14] + a[12] * a[2] * a[11] - a[12] * a[3] * a[10]
        inv[9] = -a[0] * a[9] * a[15] + a[0] * a[11] * a[13] + a[8] * a[1] * a[15] - a[8] * a[3] * a[13] - a[12] * a[1] * a[11] + a[12] * a[3] * a[9]
        inv[13] = a[0] * a[9] * a[14] - a[0] * a[10] * a[13] - a[8] * a[1] * a[14] + a[8] * a[2] * a[13] + a[12] * a[1] * a[10] - a[12] * a[2] * a[9]
        inv[2] = a[1] * a[6] * a[15] - a[1] * a[7] * a[14] - a[5] * a[2] * a[15] + a[5] * a[3] * a[14] + a[13] * a[2] * a[7] - a[13] * a[3] * a[6]
        inv[6] = -a[0] * a[6] * a[15] + a[0] * a[7] * a[14] + a[4] * a[2] * a[15] - a[4] * a[3] * a[14] - a[12] * a[2] * a[7] + a[12] * a[3] * a[6]
        inv[10] = a[0] * a[5] * a[15] - a[0] * a[7] * a[13] - a[4] * a[1] * a[15] + a[4] * a[3] * a[13] + a[12] * a[1] * a[7] - a[12] * a[3] * a[5]
        inv[14] = -a[0] * a[5] * a[14] + a[0] * a[6] * a[13] + a[4] * a[1] * a[14] - a[4] * a[2] * a[13] - a[12] * a[1] * a[6] + a[12] * a[2] * a[5]
        inv[3] = -a[1] * a[6] * a[11] + a[1] * a[7] * a[10] + a[5] * a[2] * a[11] - a[5] * a[3] * a[10] - a[9] * a[2] * a[7] + a[9] * a[3] * a[6]
        inv[7] = a[0] * a[6] * a[11] - a[0] * a[7] * a[10] - a[4] * a[2] * a[11] + a[4] * a[3] * a[10] + a[8] * a[2] * a[7] - a[8] * a[3] * a[6]
        inv[11] = -a[0] * a[5] * a[11] + a[0] * a[7] * a[9] + a[4] * a[1] * a[11] - a[4] * a[3] * a[9] - a[8] * a[1] * a[7] + a[8] * a[3] * a[5]
        inv[15] = a[0] * a[5] * a[10] - a[0] * a[6] * a[9] - a[4] * a[1] * a[10] + a[4] * a[2] * a[9] + a[8] * a[1] * a[6] - a[8] * a[2] * a[5]
        var det = a[0] * inv[0] + a[1] * inv[4] + a[2] * inv[8] + a[3] * inv[12]
        if (abs(det) < 1e-20f) return Mat4()
        det = 1f / det
        for (i in 0 until 16) inv[i] *= det
        return Mat4(inv)
    }

    /** 分解为 TRS（假设没有切变）。 */
    fun decompose(): Triple<Vec3, Quat, Vec3> {
        val t = translation
        val cx = Vec3(m[0], m[1], m[2]); val cy = Vec3(m[4], m[5], m[6]); val cz = Vec3(m[8], m[9], m[10])
        var sx = cx.length(); val sy = cy.length(); val sz = cz.length()
        if (cx.cross(cy).dot(cz) < 0) sx = -sx
        val r = Mat3.columns(
            if (sx != 0f) cx / sx else Vec3(1f, 0f, 0f),
            if (sy != 0f) cy / sy else Vec3(0f, 1f, 0f),
            if (sz != 0f) cz / sz else Vec3(0f, 0f, 1f),
        )
        return Triple(t, Quat.fromMat3(r), Vec3(sx, sy, sz))
    }

    fun copyArray() = m.copyOf()

    companion object {
        fun identityArray() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        fun translation(t: Vec3) = Mat4(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, t.x, t.y, t.z, 1f))
        fun scale(s: Vec3) = Mat4(floatArrayOf(s.x, 0f, 0f, 0f, 0f, s.y, 0f, 0f, 0f, 0f, s.z, 0f, 0f, 0f, 0f, 1f))

        fun trs(t: Vec3, r: Quat, s: Vec3): Mat4 {
            val rm = r.toMat3()
            val a = FloatArray(16)
            for (c in 0 until 3) {
                val sc = s[c]
                for (rr in 0 until 3) a[c * 4 + rr] = rm[rr, c] * sc
            }
            a[12] = t.x; a[13] = t.y; a[14] = t.z; a[15] = 1f
            return Mat4(a)
        }
    }
}

/**
 * SceneKit `simdEulerAngles` 约定（x 俯仰、y 偏航、z 翻滚）：
 * 按节点自身坐标轴依次 roll → yaw → pitch，即 q = qz · qy · qx。
 * Moon Action 与 iOS 版 Moon Studio 的关节值都使用这个约定。
 */
object SceneKitEuler {
    fun toQuat(e: Vec3): Quat {
        val qx = Quat.axisAngle(e.x, Vec3(1f, 0f, 0f))
        val qy = Quat.axisAngle(e.y, Vec3(0f, 1f, 0f))
        val qz = Quat.axisAngle(e.z, Vec3(0f, 0f, 1f))
        return qz * qy * qx
    }

    fun fromQuat(q0: Quat): Vec3 {
        val q = q0.normalized()
        val x = atan2(2 * (q.w * q.x + q.y * q.z), 1 - 2 * (q.x * q.x + q.y * q.y))
        val y = asin(max(-1f, min(1f, 2 * (q.w * q.y - q.z * q.x))))
        val z = atan2(2 * (q.w * q.z + q.x * q.y), 1 - 2 * (q.y * q.y + q.z * q.z))
        return Vec3(x, y, z)
    }
}

const val PI_F = Math.PI.toFloat()
