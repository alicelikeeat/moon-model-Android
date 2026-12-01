package com.moonmodel.studio.core.moves

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal

/**
 * JSON 设置与输出：键排序、两空格缩进、`"key" : value`、斜杠不转义，
 * 与 iOS 版 JSONEncoder(.prettyPrinted, .sortedKeys, .withoutEscapingSlashes) 输出风格相同。
 */
object MoveJson {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }

    fun pretty(e: JsonElement): String = StringBuilder().also { write(e, it, 0) }.toString()

    private fun write(e: JsonElement, sb: StringBuilder, indent: Int) {
        when (e) {
            is JsonNull -> sb.append("null")
            is JsonObject -> {
                if (e.isEmpty()) { sb.append("{\n\n").append("  ".repeat(indent)).append("}"); return }
                sb.append("{\n")
                val keys = e.keys.sorted()
                keys.forEachIndexed { i, k ->
                    sb.append("  ".repeat(indent + 1)).append(quote(k)).append(" : ")
                    write(e.getValue(k), sb, indent + 1)
                    if (i < keys.size - 1) sb.append(",")
                    sb.append("\n")
                }
                sb.append("  ".repeat(indent)).append("}")
            }
            is JsonArray -> {
                if (e.isEmpty()) { sb.append("[\n\n").append("  ".repeat(indent)).append("]"); return }
                sb.append("[\n")
                e.forEachIndexed { i, v ->
                    sb.append("  ".repeat(indent + 1))
                    write(v, sb, indent + 1)
                    if (i < e.size - 1) sb.append(",")
                    sb.append("\n")
                }
                sb.append("  ".repeat(indent)).append("]")
            }
            is JsonPrimitive -> when {
                e.isString -> sb.append(quote(e.content))
                e.content == "true" || e.content == "false" -> sb.append(e.content)
                else -> sb.append(number(e.content))
            }
        }
    }

    /** 最短表示、不用科学计数法、整数不带 ".0"。 */
    fun number(raw: String): String = runCatching {
        val bd = BigDecimal(raw).stripTrailingZeros()
        val s = bd.toPlainString()
        if (s == "-0") "-0" else s
    }.getOrDefault(raw)

    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
