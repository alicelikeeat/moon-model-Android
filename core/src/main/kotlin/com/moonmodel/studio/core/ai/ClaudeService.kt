package com.moonmodel.studio.core.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.moonmodel.studio.core.scene.ModelReport
import com.moonmodel.studio.core.scene.OptimizationAction
import com.moonmodel.studio.core.scene.OptimizationKind
import com.moonmodel.studio.core.scene.TargetProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Duration

data class AIPlan(val summary: String, val score: Int, val actions: List<OptimizationAction>, val modelUsed: String)

class ClaudeException(message: String) : Exception(message)

/**
 * 把模型体检报告发给 Claude，拿回结构化的优化方案（iOS ClaudeService.swift 的移植，用官方 Anthropic Java SDK）。
 * 只发送统计数据（面数、贴图尺寸、骨骼数等），不上传模型文件。
 */
object ClaudeService {
    const val DEFAULT_MODEL = "claude-opus-5-5"

    val models: List<Pair<String, String>> = listOf(
        "claude-opus-5-5" to "Claude Opus 5.5（推荐 / recommended）",
        "claude-sonnet-5-5" to "Claude Sonnet 5.5（更快 / faster）",
        "claude-haiku-5-5" to "Claude Haiku 5.5（最省 / cheapest）",
    )

    /** 支持服务端拒答回退的模型（Haiku 不支持）。 */
    private val fallbackModels = setOf("claude-opus-5-5", "claude-sonnet-5-5")

    val systemPrompt = """
        你是资深的实时 3D 技术美术，负责为 Android 应用（Filament / ARCore / 手机游戏）优化 3D 模型。
        你会收到一份模型体检报告（JSON），以及用户的优化目标。请给出一份可以直接执行的优化方案。

        只能使用下面这些动作，value 的含义如下：
        - downscale_textures：value = 贴图最长边像素上限（如 1024、2048）
        - compress_textures：value = JPEG 质量 0.4–0.95，只作用于不透明贴图
        - merge_duplicate_materials：合并完全相同的材质，value 填 0
        - remove_empty_nodes：删除没有网格/灯光/相机/动画的空节点，骨骼不受影响，value 填 0
        - decimate_static_meshes：value = 静态网格保留的三角面比例 0.05–0.95；蒙皮网格不会被减面
        - normalize_scale：value = 目标高度（米），仅在尺寸明显不合理时使用
        - ground_and_center：把模型底部放到 y=0 并水平居中，value 填 0

        原则：
        - 只提出报告数据能支持的动作；预算内的指标不要动。
        - 骨骼、蒙皮和动画是资产的核心，任何动作都不能破坏它们。
        - 减面比例要保守：除非严重超预算，否则不低于 0.3。
        - reason 用一句话说明依据的数据，先写简体中文，再用 " / " 接英文。summary 同样中英双语，2–4 句。
        - score 是你预计优化后的 0–100 分。
    """.trimIndent()

    /** 结构化输出的 JSON Schema。 */
    val schema: Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to mapOf(
            "summary" to mapOf("type" to "string"),
            "score" to mapOf("type" to "integer"),
            "actions" to mapOf(
                "type" to "array",
                "items" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "type" to mapOf("type" to "string", "enum" to OptimizationKind.entries.map { it.id }),
                        "value" to mapOf("type" to "number"),
                        "reason" to mapOf("type" to "string"),
                    ),
                    "required" to listOf("type", "value", "reason"),
                    "additionalProperties" to false,
                ),
            ),
        ),
        "required" to listOf("summary", "score", "actions"),
        "additionalProperties" to false,
    )

    @Serializable
    data class PlanDTO(val summary: String, val score: Int, val actions: List<ActionDTO>) {
        @Serializable
        data class ActionDTO(val type: String, val value: Double, val reason: String)
    }

    private val reportJson = Json { prettyPrint = true; encodeDefaults = true }
    private val lenient = Json { ignoreUnknownKeys = true }

    fun userText(report: ModelReport, profile: TargetProfile, goal: String): String = """
        目标平台：${profile.title}（三角面预算 ${profile.triangleBudget}，贴图上限 ${profile.textureMax}px，Draw Call 预算 ${profile.drawCallBudget}，骨骼预算 ${profile.boneBudget}）
        用户目标：${goal.ifBlank { "按目标平台做常规优化" }}

        <model_report>
        ${reportJson.encodeToString(ModelReport.serializer(), report)}
        </model_report>
    """.trimIndent()

    fun buildParams(report: ModelReport, profile: TargetProfile, goal: String, model: String): MessageCreateParams {
        val schemaBuilder = JsonOutputFormat.Schema.builder()
        for ((k, v) in schema) schemaBuilder.putAdditionalProperty(k, JsonValue.from(v))
        val builder = MessageCreateParams.builder()
            .model(model)
            .maxTokens(16000L)
            .system(systemPrompt)
            .outputConfig(
                OutputConfig.builder()
                    .effort(OutputConfig.Effort.MEDIUM)
                    .format(JsonOutputFormat.builder().schema(schemaBuilder.build()).build())
                    .build(),
            )
            .addUserMessage(userText(report, profile, goal))
        if (model in fallbackModels) {
            // 服务端拒答回退：按拒答类别自动换模型重试
            builder.putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            builder.putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
        }
        return builder.build()
    }

    fun client(apiKey: String): AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .timeout(Duration.ofMinutes(5))
        .build()

    /** 阻塞调用（App 在 IO 线程里调用）。 */
    fun plan(apiKey: String, report: ModelReport, profile: TargetProfile, goal: String, model: String = DEFAULT_MODEL): AIPlan {
        if (apiKey.isBlank()) throw ClaudeException("请先在「设置」里填写 Anthropic API Key。 / Add your Anthropic API key in Settings first.")
        val client = client(apiKey)
        val response = try {
            client.messages().create(buildParams(report, profile, goal, model))
        } catch (e: AnthropicServiceException) {
            throw ClaudeException("Claude API 错误 ${e.statusCode()}：${e.message} / Claude API error ${e.statusCode()}: ${e.message}")
        } catch (e: Exception) {
            throw ClaudeException("网络错误：${e.message} / Network error: ${e.message}")
        } finally {
            client.close()
        }
        val stop = response.stopReason().orElse(null)
        if (stop == StopReason.REFUSAL) {
            val explanation = response.stopDetails().flatMap { it.explanation() }.orElse("")
            throw ClaudeException("Claude 拒绝了这次请求。$explanation / Claude declined this request. $explanation")
        }
        if (stop == StopReason.MAX_TOKENS) throw ClaudeException("回复被截断，请重试。 / The reply was cut off; try again.")
        val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.lastOrNull()
            ?: throw ClaudeException("无法解析 Claude 的回复：没有文本内容 / Couldn't parse Claude's reply: no text")
        return parsePlan(text, response.model().asString())
    }

    fun parsePlan(text: String, modelUsed: String): AIPlan {
        val dto = try {
            lenient.decodeFromString(PlanDTO.serializer(), text)
        } catch (e: Exception) {
            throw ClaudeException("无法解析 Claude 的回复：${e.message} / Couldn't parse Claude's reply: ${e.message}")
        }
        val actions = dto.actions.mapNotNull { a ->
            val kind = OptimizationKind.of(a.type) ?: return@mapNotNull null
            val value = kind.valueRange?.let { a.value.coerceIn(it.start, it.endInclusive) } ?: a.value
            OptimizationAction(kind, value, a.reason)
        }
        return AIPlan(dto.summary, dto.score, actions, modelUsed)
    }
}
