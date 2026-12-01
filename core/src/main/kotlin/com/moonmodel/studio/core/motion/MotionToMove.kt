package com.moonmodel.studio.core.motion

import com.moonmodel.studio.core.math.PI_F
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.MACategory
import com.moonmodel.studio.core.moves.MAEase
import com.moonmodel.studio.core.moves.MAHitReact
import com.moonmodel.studio.core.moves.MAJoint
import com.moonmodel.studio.core.moves.MAKey
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.core.moves.MoveEvaluator
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 视频动作 → Moon Action 招式：补帧、平滑、换算关节、找命中帧、精简关键帧（iOS MotionToMove.swift 的移植）。 */
object MotionToMove {
    data class Options(
        val mirror: Boolean = false,
        /** 提取身体位移（冲刺 / 跳起）。单摄像头的前后距离不太准，可以关掉。 */
        val extractBody: Boolean = true,
        val maxKeys: Int = 10,
        /** 关键帧精简的误差阈值（弧度 / 米） */
        val tolerance: Float = 0.12f,
        val name: String = "视频招式",
    )

    data class Output(
        val move: MAMove,
        /** 逐帧换算结果（未精简），用于对比预览 */
        val dense: List<MoveEvaluator.Sample>,
        val times: List<Double>,
        val impactFrame: Int,
        val effector: BodyPoint,
    )

    class BuildException(message: String) : Exception(message)

    val tooFewFrames get() = BuildException("识别到的人体帧太少（至少需要 4 帧）。请换一段人物清晰、全身入镜的视频。 / Too few body frames detected (need at least 4). Try a clearer, full-body video.")
    val noReference get() = BuildException("第一帧缺少髋部关节，无法确定人物朝向。请把开始时间往后调一点。 / The first frame has no hips; move the start time later.")

    // MARK: - 补帧与平滑

    /** 把识别失败的帧用前后帧插值补上，去掉开头 / 结尾识别失败的帧。 */
    fun fillGaps(frames: List<BodyFrame?>, times: List<Double>): Pair<List<BodyFrame>, List<Double>> {
        val first = frames.indexOfFirst { it != null }
        val last = frames.indexOfLast { it != null }
        if (first < 0 || last < 0) return Pair(emptyList(), emptyList())
        val out = ArrayList<BodyFrame>()
        val outTimes = ArrayList<Double>()
        var prev = first
        for (i in first..last) {
            val f = frames[i]
            if (f != null) {
                out.add(f)
                prev = i
            } else {
                val next = (i..last).firstOrNull { frames[it] != null } ?: prev
                val a = frames[prev]!!
                val b = frames[next]!!
                val k = (i - prev).toFloat() / max(1, next - prev).toFloat()
                val g = LinkedHashMap<BodyPoint, Vec3>()
                for (p in BodyPoint.entries) {
                    val pa = a[p]; val pb = b[p]
                    if (pa != null && pb != null) g[p] = pa.mix(pb, k) else (pa ?: pb)?.let { g[p] = it }
                }
                out.add(g)
            }
            outTimes.add(times[i])
        }
        return Pair(out, outTimes)
    }

    /**
     * One Euro 滤波（Casiez 2012），正向 + 反向各跑一遍取平均以消除延迟。
     * 速度越快截止频率越高：静止时强力去抖，快速出拳时几乎不平滑。
     */
    fun oneEuro(frames: List<BodyFrame>, times: List<Double>, minCutoff: Float = 1.5f, beta: Float = 1.2f, dCutoff: Float = 1.0f): List<BodyFrame> {
        if (frames.size <= 2) return frames
        fun alpha(cutoff: Float, dt: Float): Float {
            val tau = 1 / (2 * PI_F * cutoff)
            return 1 / (1 + tau / max(dt, 1e-4f))
        }
        fun pass(order: List<Int>): List<MutableMap<BodyPoint, Vec3>> {
            val out = frames.map { LinkedHashMap(it) as MutableMap<BodyPoint, Vec3> }
            for (p in BodyPoint.entries) {
                var prevX: Vec3? = null
                var prevDx = Vec3.ZERO
                var prevT = 0.0
                for (i in order) {
                    val x = frames[i][p] ?: continue
                    val px = prevX
                    if (px == null) { prevX = x; prevT = times[i]; continue }
                    val dt = abs(times[i] - prevT).toFloat()
                    val dx = (x - px) / max(dt, 1e-4f)
                    val edx = prevDx.mix(dx, alpha(dCutoff, dt))
                    val cutoff = minCutoff + beta * edx.length()
                    val filtered = px.mix(x, alpha(cutoff, dt))
                    out[i][p] = filtered
                    prevX = filtered
                    prevDx = edx
                    prevT = times[i]
                }
            }
            return out
        }
        val forward = pass(frames.indices.toList())
        val backward = pass(frames.indices.reversed().toList())
        return frames.indices.map { i ->
            val f = LinkedHashMap<BodyPoint, Vec3>()
            for (p in BodyPoint.entries) {
                val a = forward[i][p]; val b = backward[i][p]
                if (a != null && b != null) f[p] = (a + b) / 2f else frames[i][p]?.let { f[p] = it }
            }
            f
        }
    }

    /** 居中滑动平均（半径 r 帧）。 */
    fun smooth(frames: List<BodyFrame>, radius: Int): List<BodyFrame> {
        if (radius <= 0 || frames.size <= 2) return frames
        return frames.indices.map { i ->
            val f = LinkedHashMap<BodyPoint, Vec3>()
            for (p in BodyPoint.entries) {
                var sum = Vec3.ZERO
                var n = 0f
                for (j in max(0, i - radius)..min(frames.size - 1, i + radius)) {
                    frames[j][p]?.let { sum += it; n += 1 }
                }
                if (n > 0) f[p] = sum / n
            }
            f
        }
    }

    // MARK: - 生成招式

    fun build(
        raw: List<BodyFrame?>,
        rawTimes: List<Double>,
        @Suppress("UNUSED_PARAMETER") fps: Double,
        options: Options = Options(),
        now: Long = System.currentTimeMillis(),
    ): Output {
        val (filled, times) = fillGaps(raw, rawTimes)
        if (filled.size < 4) throw tooFewFrames
        // 自适应平滑：慢动作时去抖，出拳 / 出腿的高速段几乎不平滑，保留打击的峰值
        val frames = oneEuro(filled, times)

        // 「上」：所有帧的站立线（脚踝中点 → 颈）取平均，再吸附到最近的相机坐标轴。
        val f0 = frames[0]
        var sum = Vec3.ZERO
        for (f in frames) {
            val neck = f[BodyPoint.neck]
            val al = f[BodyPoint.ankleL]
            val ar = f[BodyPoint.ankleR]
            val root = f[BodyPoint.root]
            if (neck != null && al != null && ar != null) sum += (neck - (al + ar) / 2f).normalized()
            else if (neck != null && root != null) sum += (neck - root).normalized()
        }
        val up = snapToAxis(if (sum.length() > 1e-4f) sum.normalized() else Vec3(0f, 1f, 0f))
        val retargeter = PoseRetargeter.create(f0, up) ?: throw noReference

        // 逐帧换算
        var dense = ArrayList<MoveEvaluator.Sample>()
        var last = MoveEvaluator.Sample(MoveEvaluator.defaultStance, Vec3.ZERO, Vec3.ZERO)
        for (f in frames) {
            val r = retargeter.retarget(f, options.mirror)
            if (r == null) { dense.add(last); continue }
            val pose = LinkedHashMap(last.pose)
            for ((j, v) in r.pose) pose[j] = v
            val s = MoveEvaluator.Sample(pose, if (options.extractBody) r.body else Vec3.ZERO, r.rot)
            dense.add(s)
            last = s
        }
        dense = ArrayList(unwrapAndSmooth(dense, 0))

        // 命中帧：手 / 脚相对身体速度最快之后、伸展最远的那一帧
        val (impact, effector) = findImpact(frames, times, options.mirror)

        // 关键帧精简
        val keyIdx = reduce(dense, times, listOf(0, impact, dense.size - 1), options.maxKeys, options.tolerance)
        val t0 = times[keyIdx[0]]
        val keys = ArrayList<MAKey>()
        keyIdx.forEachIndexed { n, i ->
            val s = dense[i]
            val pose = LinkedHashMap<MAJoint, Vec3>()
            for ((j, v) in s.pose) {
                val c = v.clamp(-6.5f, 6.5f)
                pose[j] = c.copy(x = j.clampX(c.x))
            }
            val t = max(0.04, (times[i] - t0) + 0.06)
            keys.add(
                MAKey(
                    t = roundHalfAway(t * 1000) / 1000,
                    ease = if (i == impact) MAEase.snap else if (n == 0) MAEase.inOut else MAEase.out,
                    pose = pose,
                    body = s.body.clamp(-4.5f, 4.5f),
                    rot = s.rot.clamp(-24f, 24f),
                ),
            )
        }
        // 保证时间严格递增
        for (i in 1 until keys.size) if (keys[i].t <= keys[i - 1].t) keys[i] = keys[i].copy(t = keys[i - 1].t + 0.01)
        val impactKey = keyIdx.indexOf(impact).let { if (it < 0) 0 else it }

        val react = guessReact(frames, impact, effector)
        val move = MAMove(
            id = "video${(now / 1000) % 1_000_000}", name = options.name, category = MACategory.strike,
            impact = keys[impactKey].t, blendOut = 0.2, hitReact = react, keys = keys,
        )
        return Output(move, dense, times.map { it - times[0] }, impact, effector)
    }

    private fun roundHalfAway(v: Double) = if (v >= 0) floor(v + 0.5) else -floor(-v + 0.5)

    /** 吸附到最近的坐标轴（±X / ±Y / ±Z）。 */
    fun snapToAxis(v: Vec3): Vec3 {
        val axes = listOf(Vec3(1f, 0f, 0f), Vec3(-1f, 0f, 0f), Vec3(0f, 1f, 0f), Vec3(0f, -1f, 0f), Vec3(0f, 0f, 1f), Vec3(0f, 0f, -1f))
        return axes.maxBy { it.dot(v) }
    }

    /** 角度去缠绕 + 平滑。 */
    fun unwrapAndSmooth(s: List<MoveEvaluator.Sample>, radius: Int): List<MoveEvaluator.Sample> {
        if (s.size <= 1) return s
        val out = s.toMutableList()
        fun unwrapVec(v0: Vec3, p: Vec3): Vec3 {
            var v = v0
            for (c in 0 until 3) {
                var x = v[c]
                while (x - p[c] > PI_F) x -= 2 * PI_F
                while (x - p[c] < -PI_F) x += 2 * PI_F
                v = v.with(c, x)
            }
            return v
        }
        for (j in MAJoint.entries) {
            for (i in 1 until out.size) {
                val v = out[i].pose[j] ?: continue
                val p = out[i - 1].pose[j] ?: continue
                out[i] = out[i].copy(pose = out[i].pose + (j to unwrapVec(v, p)))
            }
        }
        for (i in 1 until out.size) out[i] = out[i].copy(rot = unwrapVec(out[i].rot, out[i - 1].rot))
        if (radius <= 0) return out
        val src = out.toList()
        for (i in out.indices) {
            val lo = max(0, i - radius)
            val hi = min(src.size - 1, i + radius)
            val n = (hi - lo + 1).toFloat()
            val pose = LinkedHashMap<MAJoint, Vec3>()
            for (j in MAJoint.entries) {
                var sum = Vec3.ZERO
                for (k in lo..hi) sum += src[k].pose[j] ?: Vec3.ZERO
                pose[j] = sum / n
            }
            var body = Vec3.ZERO
            var rot = Vec3.ZERO
            for (k in lo..hi) { body += src[k].body; rot += src[k].rot }
            out[i] = MoveEvaluator.Sample(pose, body / n, rot / n)
        }
        return out
    }

    fun findImpact(frames: List<BodyFrame>, times: List<Double>, mirror: Boolean): Pair<Int, BodyPoint> {
        val effectors = listOf(
            BodyPoint.wristL to BodyPoint.shoulderL, BodyPoint.wristR to BodyPoint.shoulderR,
            BodyPoint.ankleL to BodyPoint.hipL, BodyPoint.ankleR to BodyPoint.hipR,
        )
        var bestSpeed = 0f
        var bestFrame = frames.size / 2
        var bestEffector = BodyPoint.wristR
        for ((e, _) in effectors) {
            for (i in 1 until frames.size) {
                val a = frames[i - 1][e] ?: continue
                val b = frames[i][e] ?: continue
                val ra = frames[i - 1][BodyPoint.root] ?: continue
                val rb = frames[i][BodyPoint.root] ?: continue
                val dt = max(1e-3, times[i] - times[i - 1]).toFloat()
                val speed = ((b - rb) - (a - ra)).length() / dt
                if (speed > bestSpeed) { bestSpeed = speed; bestFrame = i; bestEffector = e }
            }
        }
        // 速度峰值后 0.15 s 内伸展最远的一帧
        val anchor = effectors.first { it.first == bestEffector }.second
        var impact = bestFrame
        var reach = -1f
        for (i in bestFrame until frames.size) {
            if (times[i] - times[bestFrame] > 0.15) continue
            val e = frames[i][bestEffector] ?: continue
            val a = frames[i][anchor] ?: continue
            val d = (e - a).length()
            if (d > reach) { reach = d; impact = i }
        }
        impact = min(max(impact, 1), frames.size - 1)
        var effector = bestEffector
        if (mirror) {
            effector = when (effector) {
                BodyPoint.wristL -> BodyPoint.wristR; BodyPoint.wristR -> BodyPoint.wristL
                BodyPoint.ankleL -> BodyPoint.ankleR; BodyPoint.ankleR -> BodyPoint.ankleL
                else -> effector
            }
        }
        return Pair(impact, effector)
    }

    fun guessReact(frames: List<BodyFrame>, impact: Int, effector: BodyPoint): MAHitReact {
        val f = frames[impact]
        val prev = frames[max(0, impact - 2)]
        val e = f[effector] ?: return MAHitReact.head
        val pe = prev[effector] ?: return MAHitReact.head
        val root = f[BodyPoint.root] ?: return MAHitReact.head
        val neck = f[BodyPoint.neck] ?: return MAHitReact.head
        val up = (neck - root).normalized()
        val rising = (e - pe).dot(up)
        val height = (e - root).dot(up)
        val torso = (neck - root).length()
        return when (effector) {
            BodyPoint.ankleL, BodyPoint.ankleR -> {
                if (height < -0.6f * torso) MAHitReact.trip                       // 低扫
                else if (height > 0.3f * torso) MAHitReact.spin else MAHitReact.gut // 高踢 → 旋转；中段 → 腹部
            }
            else -> {
                if (rising > 0.08f && height > 0.6f * torso) MAHitReact.launch        // 上勾拳
                else if (height < 0.3f * torso) MAHitReact.gut else MAHitReact.head
            }
        }
    }

    /** 贪心关键帧精简：不断加入误差最大的一帧，直到误差低于阈值或达到上限。 */
    fun reduce(s: List<MoveEvaluator.Sample>, times: List<Double>, must: List<Int>, maxKeys: Int, tolerance: Float): List<Int> {
        val keys = must.filter { it >= 0 && it < s.size }.toSet().sorted().toMutableList()
        fun value(i: Int): FloatArray {
            val v = ArrayList<Float>()
            for (j in MAJoint.entries) { val p = s[i].pose[j] ?: Vec3.ZERO; v += p.x; v += p.y; v += p.z }
            v += listOf(s[i].body.x * 2, s[i].body.y * 2, s[i].body.z * 2, s[i].rot.x, s[i].rot.y, s[i].rot.z)
            return v.toFloatArray()
        }
        val values = s.indices.map(::value)
        while (keys.size < maxKeys) {
            var worstErr = 0f
            var worstIndex = -1
            for (seg in 0 until keys.size - 1) {
                val a = keys[seg]; val b = keys[seg + 1]
                if (b - a <= 1) continue
                for (i in (a + 1) until b) {
                    val k = ((times[i] - times[a]) / max(1e-6, times[b] - times[a])).toFloat()
                    var err = 0f
                    for (c in values[i].indices) {
                        val lerp = values[a][c] + (values[b][c] - values[a][c]) * k
                        err = max(err, abs(values[i][c] - lerp))
                    }
                    if (err > worstErr) { worstErr = err; worstIndex = i }
                }
            }
            if (worstIndex < 0 || worstErr <= tolerance) break
            keys.add(worstIndex)
            keys.sort()
        }
        return keys
    }
}
