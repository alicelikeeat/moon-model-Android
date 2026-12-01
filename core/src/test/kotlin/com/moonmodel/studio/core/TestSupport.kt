package com.moonmodel.studio.core

import com.moonmodel.studio.core.scene.ImageCodec
import com.moonmodel.studio.core.scene.ImageInfo
import com.moonmodel.studio.core.scene.MImage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

object Fixtures {
    fun file(name: String): File {
        val url = Fixtures::class.java.getResource("/fixtures/$name") ?: error("missing fixture $name")
        return File(url.toURI())
    }

    fun tempDir(): File = Files.createTempDirectory("moon").toFile()

    /** 导出的 GLB 放到这里，CI 用 Khronos glTF Validator 检查。 */
    fun exportDir(): File = File(System.getProperty("moon.export.dir") ?: "build/exported-glb").also { it.mkdirs() }
}

/** JVM 测试用的贴图编解码（ImageIO；WebP 不支持时保持原样）。 */
object JvmImageCodec : ImageCodec {
    override fun downscale(image: MImage, maxEdge: Int): Pair<ByteArray, String>? {
        val src = ImageIO.read(image.bytes.inputStream()) ?: return null
        val edge = maxOf(src.width, src.height)
        if (edge <= maxEdge) return null
        val s = maxEdge.toDouble() / edge
        val w = maxOf(1, Math.round(src.width * s).toInt())
        val h = maxOf(1, Math.round(src.height * s).toInt())
        val alpha = ImageInfo.mayHaveAlpha(image.bytes)
        val out = BufferedImage(w, h, if (alpha) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.drawImage(src.getScaledInstance(w, h, java.awt.Image.SCALE_SMOOTH), 0, 0, null)
        g.dispose()
        val bos = ByteArrayOutputStream()
        ImageIO.write(out, "png", bos)
        return Pair(bos.toByteArray(), "image/png")
    }

    override fun compressJpeg(image: MImage, quality: Double): ByteArray? {
        if (ImageInfo.mayHaveAlpha(image.bytes)) return null
        val src = ImageIO.read(image.bytes.inputStream()) ?: return null
        val rgb = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_RGB)
        rgb.createGraphics().apply { drawImage(src, 0, 0, null); dispose() }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val bos = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(bos).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality.toFloat() }
            writer.write(null, IIOImage(rgb, null, null), p)
        }
        writer.dispose()
        return bos.toByteArray()
    }
}
