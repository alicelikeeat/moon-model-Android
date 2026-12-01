package com.moonmodel.studio.core.scene

/** 读取 PNG / JPEG / WebP / GIF / BMP / KTX2 的像素尺寸和类型，不解码。 */
object ImageInfo {
    fun mimeType(b: ByteArray): String? = when {
        b.size >= 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte() -> "image/png"
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
        b.size >= 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "image/webp"
        b.size >= 6 && String(b, 0, 3, Charsets.ISO_8859_1) == "GIF" -> "image/gif"
        b.size >= 2 && b[0] == 'B'.code.toByte() && b[1] == 'M'.code.toByte() -> "image/bmp"
        b.size >= 12 && b[0] == 0xAB.toByte() && b[1] == 'K'.code.toByte() && b[2] == 'T'.code.toByte() && b[3] == 'X'.code.toByte() -> "image/ktx2"
        else -> null
    }

    private fun u16be(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u16le(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun u24le(b: ByteArray, o: Int) = u16le(b, o) or ((b[o + 2].toInt() and 0xFF) shl 16)
    private fun u32be(b: ByteArray, o: Int) = (u16be(b, o) shl 16) or u16be(b, o + 2)
    private fun i32le(b: ByteArray, o: Int) = u16le(b, o) or (u16le(b, o + 2) shl 16)

    fun size(b: ByteArray): Pair<Int, Int>? = try {
        when (mimeType(b)) {
            "image/png" -> if (b.size >= 24) Pair(u32be(b, 16), u32be(b, 20)) else null
            "image/jpeg" -> jpegSize(b)
            "image/webp" -> webpSize(b)
            "image/gif" -> Pair(u16le(b, 6), u16le(b, 8))
            "image/bmp" -> if (b.size >= 26) Pair(i32le(b, 18), kotlin.math.abs(i32le(b, 22))) else null
            "image/ktx2" -> if (b.size >= 28) Pair(i32le(b, 20), i32le(b, 24)) else null
            else -> null
        }
    } catch (_: IndexOutOfBoundsException) { null }

    private fun jpegSize(b: ByteArray): Pair<Int, Int>? {
        var i = 2
        while (i + 9 < b.size) {
            if (b[i] != 0xFF.toByte()) { i++; continue }
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7 || marker == 0xFF) { i += if (marker == 0xFF) 1 else 2; continue }
            val len = u16be(b, i + 2)
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                return Pair(u16be(b, i + 7), u16be(b, i + 5))
            }
            i += 2 + len
        }
        return null
    }

    private fun webpSize(b: ByteArray): Pair<Int, Int>? {
        val chunk = String(b, 12, 4, Charsets.ISO_8859_1)
        return when (chunk) {
            "VP8 " -> Pair(u16le(b, 26) and 0x3FFF, u16le(b, 28) and 0x3FFF)
            "VP8L" -> {
                val b0 = b[21].toInt() and 0xFF; val b1 = b[22].toInt() and 0xFF
                val b2 = b[23].toInt() and 0xFF; val b3 = b[24].toInt() and 0xFF
                Pair(1 + (((b1 and 0x3F) shl 8) or b0), 1 + (((b3 and 0xF) shl 10) or (b2 shl 2) or ((b1 and 0xC0) shr 6)))
            }
            "VP8X" -> Pair(1 + u24le(b, 24), 1 + u24le(b, 27))
            else -> null
        }
    }

    /** 文件头判断是否带 alpha（PNG 颜色类型 4/6 或 tRNS；WebP VP8X alpha 标志 / VP8L）。JPEG 永远不透明。 */
    fun mayHaveAlpha(b: ByteArray): Boolean = when (mimeType(b)) {
        "image/jpeg" -> false
        "image/png" -> {
            val colorType = if (b.size > 25) b[25].toInt() and 0xFF else 6
            colorType == 4 || colorType == 6 || String(b, 0, minOf(b.size, 4096), Charsets.ISO_8859_1).contains("tRNS")
        }
        "image/webp" -> {
            val chunk = String(b, 12, 4, Charsets.ISO_8859_1)
            when (chunk) { "VP8X" -> (b[20].toInt() and 0x10) != 0; "VP8L" -> true; else -> false }
        }
        else -> true
    }
}
