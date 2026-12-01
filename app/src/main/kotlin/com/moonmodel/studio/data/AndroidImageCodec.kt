package com.moonmodel.studio.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.moonmodel.studio.core.scene.ImageCodec
import com.moonmodel.studio.core.scene.ImageInfo
import com.moonmodel.studio.core.scene.MImage
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/** 贴图缩小 / JPEG 压缩 / WebP→PNG（Filament 的 gltfio 不解码 WebP）。 */
object AndroidImageCodec : ImageCodec {
    private fun decode(b: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(b, 0, b.size)

    private fun encode(bmp: Bitmap, png: Boolean, quality: Int = 90): ByteArray =
        ByteArrayOutputStream().also { bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

    override fun downscale(image: MImage, maxEdge: Int): Pair<ByteArray, String>? {
        val (w, h) = image.size ?: return null
        if (maxOf(w, h) <= maxEdge) return null
        val src = decode(image.bytes) ?: return null
        val s = maxEdge.toDouble() / maxOf(w, h)
        val out = Bitmap.createScaledBitmap(src, maxOf(1, (w * s).roundToInt()), maxOf(1, (h * s).roundToInt()), true)
        val png = ImageInfo.mayHaveAlpha(image.bytes)
        return Pair(encode(out, png), if (png) "image/png" else "image/jpeg")
    }

    override fun compressJpeg(image: MImage, quality: Double): ByteArray? {
        if (ImageInfo.mayHaveAlpha(image.bytes)) return null
        val src = decode(image.bytes) ?: return null
        if (src.hasAlpha()) return null
        return encode(src, false, (quality * 100).roundToInt())
    }

    private val cache = java.util.WeakHashMap<ByteArray, MImage>()

    /** 渲染用：把 Filament 读不了的格式（WebP 等）转成 PNG。 */
    fun forRendering(image: MImage): MImage? {
        if (image.mimeType == "image/png" || image.mimeType == "image/jpeg") return null
        synchronized(cache) { cache[image.bytes]?.let { return it } }
        val bmp = decode(image.bytes) ?: return null
        return MImage(encode(bmp, true), "image/png", image.name).also { synchronized(cache) { cache[image.bytes] = it } }
    }
}
