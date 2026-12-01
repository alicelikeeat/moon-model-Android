package com.moonmodel.studio.core.moves

import com.moonmodel.studio.core.math.Vec3
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.math.floor

// Moon Action 招式格式 v1（docs/moonmove-format.md）。与 iOS 版 MoveDocument.swift / Moon Action CustomMoves.swift 一致。

/** Moon Action 的 10 个关节（顺序与 Moon Action 的 Joint.allCases 相同）。 */
enum class MAJoint(val title: String, val titleEn: String) {
    spine("躯干", "Spine"), head("头", "Head"),
    shoulderL("左肩", "L shoulder"), elbowL("左肘", "L elbow"),
    shoulderR("右肩", "R shoulder"), elbowR("右肘", "R elbow"),
    hipL("左髋", "L hip"), kneeL("左膝", "L knee"),
    hipR("右髋", "R hip"), kneeR("右膝", "R knee");

    /** 左右镜像对应的关节。 */
    val mirrored: MAJoint
        get() = when (this) {
            shoulderL -> shoulderR; shoulderR -> shoulderL
            elbowL -> elbowR; elbowR -> elbowL
            hipL -> hipR; hipR -> hipL
            kneeL -> kneeR; kneeR -> kneeL
            else -> this
        }

    /** Moon Action 对肘 / 膝的限位（Animator.juice 同样会夹紧）。 */
    val xRange: ClosedFloatingPointRange<Float>
        get() = when (this) {
            elbowL, elbowR -> -2.6f..0f
            kneeL, kneeR -> 0f..2.6f
            else -> -3.1f..3.1f
        }

    fun clampX(x: Float) = x.coerceIn(xRange.start, xRange.endInclusive)

    companion object {
        fun of(raw: String): MAJoint? = entries.firstOrNull { it.name == raw }
    }
}

enum class MAEase(val title: String, val titleEn: String) {
    linear("匀速", "Linear"), inOut("缓入缓出", "Ease in-out"), `out`("减速", "Ease out"),
    inQuad("加速", "Ease in"), snap("爆发（打击）", "Snap (strike)");

    /** 与 Moon Action Ease.f 完全相同。 */
    fun f(x: Float): Float {
        val t = maxOf(0f, minOf(1f, x))
        return when (this) {
            linear -> t
            inOut -> t * t * (3 - 2 * t)
            `out` -> 1 - (1 - t) * (1 - t)
            inQuad -> t * t
            snap -> 1 - Math.pow((1 - t).toDouble(), 4.0).toFloat()
        }
    }

    companion object {
        fun of(raw: String): MAEase? = entries.firstOrNull { it.name == raw }
    }
}

enum class MAHitReact(val title: String, val titleEn: String) {
    head("头部后仰", "Head snap"), gut("腹部弯腰", "Gut"), spin("旋转", "Spin"), trip("绊倒", "Trip"),
    slam("砸地", "Slam"), launch("击飞", "Launch"), blast("冲击波", "Blast");

    companion object {
        fun of(raw: String): MAHitReact? = entries.firstOrNull { it.name == raw }
    }
}

enum class MACategory(val title: String, val titleEn: String) {
    strike("打击", "Strike"), finisher("终结技", "Finisher"), shot("射击", "Shot"),
    idle("待机", "Idle"), victory("胜利", "Victory"), other("其他", "Other");

    val needsImpact: Boolean get() = this == strike || this == finisher

    companion object {
        fun of(raw: String): MACategory? = entries.firstOrNull { it.name == raw }
    }
}

// MARK: - 文件结构（JSON）

@Serializable
data class MoveKeyFile(
    val t: Double,
    val ease: String? = null,
    val pose: Map<String, List<Float>>? = null,
    val body: List<Float>? = null,
    val rot: List<Float>? = null,
)

@Serializable
data class MoveFile(
    val format: String = FORMAT_ID,
    val version: Int = 1,
    val id: String,
    val name: String,
    val category: String,
    val impact: Double? = null,
    val blendOut: Double? = null,
    val hold: Boolean? = null,
    val loop: Boolean? = null,
    val hitReact: String? = null,
    val hitStop: Double? = null,
    val shake: Float? = null,
    val keys: List<MoveKeyFile>,
) {
    companion object { const val FORMAT_ID = "moonaction.move" }
}

@Serializable
data class MoveAssignment(
    val fighters: List<String>,
    val strikes: List<String>? = null,
    val finishers: List<String>? = null,
)

@Serializable
data class MovePack(
    val format: String = FORMAT_ID,
    val version: Int = 1,
    val name: String? = null,
    val source: String? = null,
    val stances: Map<String, Map<String, List<Float>>>? = null,
    val moves: List<MoveFile>,
    val assign: List<MoveAssignment>? = null,
) {
    companion object { const val FORMAT_ID = "moonaction.moves" }
}

class MoveFileException(message: String) : Exception(message)

// MARK: - 编辑用的强类型模型

data class MAKey(
    val t: Double,
    val ease: MAEase = MAEase.out,
    val pose: Map<MAJoint, Vec3> = emptyMap(),
    val body: Vec3? = null,
    val rot: Vec3? = null,
)

data class MAMove(
    val id: String,
    val name: String,
    val category: MACategory,
    val impact: Double = 0.0,
    val blendOut: Double = 0.16,
    val hold: Boolean = false,
    val loop: Boolean = false,
    val hitReact: MAHitReact? = MAHitReact.head,
    val hitStop: Double? = null,
    val shake: Float? = null,
    val keys: List<MAKey>,
) {
    val duration: Double get() = keys.lastOrNull()?.t ?: 0.0

    /** 与 Moon Action 导入时的检查一致：通过这里的文件 Moon Action 一定能导入。 */
    fun validate() {
        if (!ID_REGEX.matches(id)) throw MoveFileException("招式 ID 只能用字母、数字、_ 和 -（1–48 个） / Move ID: letters, digits, _ and - (1–48)")
        if (name.trim().isEmpty()) throw MoveFileException("请填写招式名称 / Name is required")
        if (keys.isEmpty() || keys.size > 64) throw MoveFileException("需要 1–64 个关键帧 / 1–64 keyframes required")
        var last = 0.0
        keys.forEachIndexed { i, k ->
            if (!(k.t.isFinite() && k.t > last && k.t <= 20)) {
                throw MoveFileException("第 ${i + 1} 帧的时间必须递增且在 0–20 秒内 / Key ${i + 1}: time must increase and stay within 0–20 s")
            }
            last = k.t
            for ((j, v) in k.pose) {
                if (!v.isFinite() || v.maxAbs() > 7) throw MoveFileException("第 ${i + 1} 帧「${j.title}」的角度超出范围 / Key ${i + 1}: ${j.name} angle out of range")
            }
            k.body?.let { if (it.maxAbs() > 5) throw MoveFileException("第 ${i + 1} 帧身体位移超出 ±5 m / Key ${i + 1}: body offset beyond ±5 m") }
            k.rot?.let { if (it.maxAbs() > 26) throw MoveFileException("第 ${i + 1} 帧身体旋转超出范围 / Key ${i + 1}: body rotation out of range") }
        }
        if (impact > 0 && keys.none { abs(it.t - impact) < 1e-6 }) {
            throw MoveFileException("命中帧必须落在某个关键帧上 / Impact must be on a keyframe")
        }
        if (category.needsImpact && impact <= 0) throw MoveFileException("打击 / 终结技需要设置命中帧 / Strikes and finishers need an impact frame")
        if (blendOut !in 0.0..2.0) throw MoveFileException("收招时间需在 0–2 秒 / Blend-out must be 0–2 s")
    }

    fun isValid(): Boolean = runCatching { validate() }.isSuccess

    fun toFile(): MoveFile {
        fun v3(v: Vec3) = listOf(r(v.x), r(v.y), r(v.z))
        return MoveFile(
            id = id, name = name, category = category.name,
            impact = if (impact > 0) r(impact) else null,
            blendOut = r(blendOut),
            hold = if (hold) true else null,
            loop = if (loop) true else null,
            hitReact = if (category.needsImpact) (hitReact ?: MAHitReact.head).name else hitReact?.name,
            hitStop = hitStop?.let { r(it) },
            shake = shake?.let { r(it) },
            keys = keys.map { k ->
                val pose = k.pose.entries.associate { (j, v) -> j.name to v3(v) }
                MoveKeyFile(
                    t = r(k.t), ease = k.ease.name, pose = pose.ifEmpty { null },
                    body = k.body?.let(::v3), rot = k.rot?.let(::v3),
                )
            },
        )
    }

    /** 带格式检查的 JSON（排序键、缩进，与 iOS JSONEncoder 输出风格一致）。 */
    fun jsonString(): String {
        validate()
        return MoveJson.pretty(MoveJson.json.encodeToJsonElement(toFile()))
    }

    fun jsonBytes(): ByteArray = jsonString().toByteArray(Charsets.UTF_8)

    /** 左右镜像：左右肢体互换，偏航 / 翻滚取反，身体横向位移取反。 */
    fun mirrored(): MAMove = copy(keys = keys.map { k ->
        k.copy(
            pose = k.pose.entries.associate { (j, v) -> j.mirrored to Vec3(v.x, -v.y, -v.z) },
            body = k.body?.let { Vec3(-it.x, it.y, it.z) },
            rot = k.rot?.let { Vec3(it.x, -it.y, -it.z) },
        )
    })

    companion object {
        private val ID_REGEX = Regex("^[A-Za-z0-9_-]{1,48}$")

        /** Swift `.rounded()`：四舍五入（远离 0）。 */
        private fun roundHalfAway(v: Float): Float = if (v >= 0) floor(v + 0.5f) else -floor(-v + 0.5f)
        private fun roundHalfAway(v: Double): Double = if (v >= 0) floor(v + 0.5) else -floor(-v + 0.5)
        fun r(v: Float): Float = roundHalfAway(v * 10_000f) / 10_000f
        fun r(v: Double): Double = roundHalfAway(v * 10_000.0) / 10_000.0

        fun fromFile(f: MoveFile): MAMove {
            if (f.format != MoveFile.FORMAT_ID) throw MoveFileException("不是招式文件（format = ${f.format}） / Not a move file")
            if (f.version > 1) throw MoveFileException("文件版本 ${f.version} 太新 / File version ${f.version} is too new")
            val keys = f.keys.map { k ->
                val pose = LinkedHashMap<MAJoint, Vec3>()
                for ((name, v) in k.pose ?: emptyMap()) {
                    val j = MAJoint.of(name) ?: throw MoveFileException("未知关节「$name」 / Unknown joint \"$name\"")
                    if (v.size != 3) throw MoveFileException("关节「$name」需要 3 个数值 / Joint \"$name\" needs 3 numbers")
                    pose[j] = Vec3(v[0], v[1], v[2])
                }
                fun vec(a: List<Float>?): Vec3? {
                    if (a == null) return null
                    if (a.size != 3) throw MoveFileException("body / rot 需要 3 个数值 / body / rot need 3 numbers")
                    return Vec3(a[0], a[1], a[2])
                }
                val ease = MAEase.of(k.ease ?: "out") ?: throw MoveFileException("未知缓动「${k.ease ?: ""}」 / Unknown ease")
                MAKey(t = k.t, ease = ease, pose = pose, body = vec(k.body), rot = vec(k.rot))
            }
            val category = MACategory.of(f.category) ?: throw MoveFileException("未知类别「${f.category}」 / Unknown category")
            val react = f.hitReact?.let { MAHitReact.of(it) ?: throw MoveFileException("未知受击反应「$it」 / Unknown hit reaction") }
            val m = MAMove(
                id = f.id, name = f.name, category = category, impact = f.impact ?: 0.0, blendOut = f.blendOut ?: 0.16,
                hold = f.hold ?: false, loop = f.loop ?: false, hitReact = react, hitStop = f.hitStop, shake = f.shake, keys = keys,
            )
            m.validate()
            return m
        }
    }
}

/** 内置模板：Moon Action 的全部招式（iOS 版 tools/extract_moonaction_moves.py 从游戏源码生成）。 */
object MovePresets {
    val pack: MovePack? by lazy {
        val stream = MovePresets::class.java.getResourceAsStream("/MoonActionPresets.moonmoves") ?: return@lazy null
        runCatching { MoveJson.json.decodeFromString(MovePack.serializer(), stream.use { it.readBytes() }.toString(Charsets.UTF_8)) }.getOrNull()
    }

    val moves: List<MAMove> by lazy { (pack?.moves ?: emptyList()).mapNotNull { runCatching { MAMove.fromFile(it) }.getOrNull() } }

    fun move(id: String): MAMove? = moves.firstOrNull { it.id == id }

    fun stance(name: String = "default"): Map<MAJoint, Vec3> {
        val out = LinkedHashMap<MAJoint, Vec3>()
        for ((k, v) in pack?.stances?.get(name) ?: emptyMap()) {
            if (v.size == 3) MAJoint.of(k)?.let { out[it] = Vec3(v[0], v[1], v[2]) }
        }
        return out.ifEmpty { MoveEvaluator.defaultStance }
    }
}

/** 读写 .moonmove / .moonmoves。 */
object MoveLibrary {
    /** 读取用户导入的 .moonmove / .moonmoves。 */
    fun parse(data: ByteArray): List<MAMove> {
        val text = data.toString(Charsets.UTF_8)
        val obj = runCatching { MoveJson.json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        return when (obj?.get("format")?.jsonPrimitive?.contentOrNull) {
            MoveFile.FORMAT_ID -> listOf(MAMove.fromFile(decode(MoveFile.serializer(), text)))
            MovePack.FORMAT_ID -> decode(MovePack.serializer(), text).moves.map { MAMove.fromFile(it) }
            else -> throw MoveFileException("不是 Moon Action 招式文件 / Not a Moon Action move file")
        }
    }

    private fun <T> decode(s: kotlinx.serialization.KSerializer<T>, text: String): T = try {
        MoveJson.json.decodeFromString(s, text)
    } catch (e: kotlinx.serialization.SerializationException) {
        throw MoveFileException("文件格式错误 / Malformed file: ${e.message}")
    }

    /** 招式包：并指定哪些角色在战斗中使用。 */
    fun packFor(moves: List<MAMove>, name: String, fighters: List<String>): MovePack {
        moves.forEach { it.validate() }
        val strikes = moves.filter { it.category == MACategory.strike }.map { it.id }
        val finishers = moves.filter { it.category == MACategory.finisher }.map { it.id }
        val assign = if (fighters.isEmpty() || (strikes.isEmpty() && finishers.isEmpty())) null
        else listOf(MoveAssignment(fighters, strikes.ifEmpty { null }, finishers.ifEmpty { null }))
        return MovePack(name = name, moves = moves.map { it.toFile() }, assign = assign)
    }

    fun packJson(moves: List<MAMove>, name: String, fighters: List<String>): String =
        MoveJson.pretty(MoveJson.json.encodeToJsonElement(packFor(moves, name, fighters)))

    fun packFileName(name: String): String {
        val safe = name.replace("/", "-")
        return "${safe.ifEmpty { "moves" }}.moonmoves"
    }
}
