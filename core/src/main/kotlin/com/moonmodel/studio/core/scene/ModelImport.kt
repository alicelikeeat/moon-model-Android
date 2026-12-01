package com.moonmodel.studio.core.scene

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** 可导入的 3D 格式（Android 版）。 */
enum class ModelFormat(val family: String, val supportsSkeleton: Boolean) {
    glb("glTF 2.0", true), gltf("glTF 2.0", true), fbx("Autodesk FBX", true),
    obj("Wavefront", false), stl("STL", false), ply("Stanford PLY", false);

    val displayName: String get() = name.uppercase()

    companion object {
        fun ofExtension(ext: String): ModelFormat? = entries.firstOrNull { it.name == ext.lowercase() }
        fun of(file: File): ModelFormat? = ofExtension(file.extension)

        /** ZIP 解压后按这个顺序挑主模型文件。 */
        val zipPriority = listOf(glb, gltf, fbx, obj, stl, ply)

        val allExtensions: String get() = (entries.map { it.displayName } + "ZIP").joinToString(" · ")

        /** 无法解析的常见格式，附转换提示。 */
        val unsupportedHints = mapOf(
            "dae" to "不能读取 Collada (.dae)，请转换为 GLB。 / Collada (.dae) isn't supported; convert to GLB.",
            "blend" to "请在 Blender 中「文件 › 导出 › glTF 2.0 (.glb)」后再导入。 / In Blender use File › Export › glTF 2.0 (.glb).",
            "3ds" to "请先转换为 GLB / OBJ。 / Convert to GLB or OBJ first.",
            "max" to "请先从 3ds Max 导出为 FBX 或 glTF。 / Export FBX or glTF from 3ds Max.",
            "ma" to "请从 Maya 导出 FBX 或 glTF。 / Export FBX or glTF from Maya.",
            "mb" to "请从 Maya 导出 FBX 或 glTF。 / Export FBX or glTF from Maya.",
            "c4d" to "请从 Cinema 4D 导出 FBX 或 glTF。 / Export FBX or glTF from Cinema 4D.",
            "usdz" to "Android 版暂不支持 USD，请导出 GLB。 / USD isn't supported on Android yet; export GLB.",
            "usd" to "Android 版暂不支持 USD，请导出 GLB。 / USD isn't supported on Android yet; export GLB.",
            "usda" to "Android 版暂不支持 USD，请导出 GLB。 / USD isn't supported on Android yet; export GLB.",
            "usdc" to "Android 版暂不支持 USD，请导出 GLB。 / USD isn't supported on Android yet; export GLB.",
            "scn" to "SCN 是 iOS SceneKit 格式，请在 iOS 版导出 GLB。 / SCN is SceneKit-only; export GLB from the iOS app.",
        )

        fun unsupportedMessage(ext: String): String =
            unsupportedHints[ext.lowercase()] ?: "不支持 .$ext 格式。支持：$allExtensions / Unsupported .$ext. Supported: $allExtensions"
    }
}

/** 读文件头判断真实类型（与 iOS FileSniffer 相同的规则：不信扩展名）。 */
object FileSniffer {
    enum class Kind(val label: String) {
        zip("ZIP 压缩包"), glb("GLB"), gltf("glTF (JSON)"), fbx("FBX"), usdc("USD"), ply("PLY"), obj("OBJ"), stl("STL"),
        html("网页 (HTML)"), empty("空文件"), unknown("未知");

        val format: ModelFormat?
            get() = when (this) {
                glb -> ModelFormat.glb; gltf -> ModelFormat.gltf; fbx -> ModelFormat.fbx; ply -> ModelFormat.ply
                obj -> ModelFormat.obj; stl -> ModelFormat.stl
                else -> null
            }
    }

    fun header(file: File, count: Int = 4096): ByteArray? = try {
        RandomAccessFile(file, "r").use { f ->
            val n = minOf(count.toLong(), f.length()).toInt()
            ByteArray(n).also { f.readFully(it) }
        }
    } catch (_: Exception) { null }

    fun detect(file: File): Kind {
        val data = header(file) ?: return Kind.unknown
        return detect(data, file.length())
    }

    fun detect(data: ByteArray, totalLength: Long = data.size.toLong()): Kind {
        if (data.isEmpty()) return Kind.empty
        fun starts(s: String) = data.size >= s.length && String(data, 0, s.length, Charsets.ISO_8859_1) == s
        if (data.size >= 4 && data[0] == 0x50.toByte() && data[1] == 0x4B.toByte() && data[2] == 0x03.toByte() && data[3] == 0x04.toByte()) return Kind.zip
        if (starts("glTF")) return Kind.glb
        if (starts("Kaydara FBX Binary")) return Kind.fbx
        if (starts("PXR-USDC")) return Kind.usdc
        if (starts("ply")) return Kind.ply
        val text = String(data, Charsets.UTF_8)
        val trimmed = text.trim()
        if (trimmed.startsWith("; FBX") || text.contains("FBXHeaderExtension")) return Kind.fbx
        val lower = trimmed.take(200).lowercase()
        if (lower.startsWith("<!doctype html") || lower.startsWith("<html") || (lower.startsWith("<?xml") && lower.contains("<error"))) return Kind.html
        if (trimmed.startsWith("{") && text.contains("\"asset\"")) return Kind.gltf
        if (trimmed.startsWith("{") && (text.contains("\"error\"") || text.contains("\"code\""))) return Kind.html
        // Android 版额外识别 STL / OBJ（iOS 交给 ModelIO 按扩展名处理）
        if (lower.startsWith("solid") && lower.contains("facet")) return Kind.stl
        if (data.size >= 84) {
            val count = (data[80].toLong() and 0xFF) or ((data[81].toLong() and 0xFF) shl 8) or ((data[82].toLong() and 0xFF) shl 16) or ((data[83].toLong() and 0xFF) shl 24)
            if (count > 0 && 84 + count * 50 == totalLength) return Kind.stl
        }
        val objLines = trimmed.lineSequence().take(200).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
        if (objLines.isNotEmpty() && objLines.count { Regex("^(v|vn|vt|f|o|g|s|usemtl|mtllib)\\s").containsMatchIn(it) } >= objLines.size * 0.8 &&
            objLines.any { it.startsWith("v ") }
        ) return Kind.obj
        return Kind.unknown
    }

    fun validate(file: File, kind: Kind, displayName: String = file.name) {
        when (kind) {
            Kind.empty -> throw SceneLoadException(
                "「$displayName」是空文件（0 字节）。可能还没从云端下载完，或下载失败。请先在文件管理器里打开一次让它下载完成，再导入。\n" +
                    "\"$displayName\" is empty (0 bytes). It may not have finished downloading from the cloud.",
            )
            Kind.html -> throw SceneLoadException(
                "「$displayName」其实是网页或接口返回的错误信息，不是模型（下载链接过期或下载失败）。请重新从 Tripo 下载。\n" +
                    "\"$displayName\" is actually a web page or an API error, not a model (expired or failed download). Download it again.",
            )
            else -> Unit
        }
    }

    /** 按文件内容判断的真实格式（Tripo 等下载的文件扩展名可能与内容不符）。 */
    fun effectiveFormat(file: File): ModelFormat? = detect(file).format ?: ModelFormat.of(file)
}

/** 导入后的模型文件夹（<root>/<uuid>/...）。 */
data class ImportedBundle(
    val folderName: String,
    val mainFile: File,
    /** 主文件相对模型文件夹的路径（ZIP 里可能在子目录）。 */
    val mainRelativePath: String,
    val format: ModelFormat,
    val size: Long,
)

/**
 * 模型文件存储：<root>/<uuid>/ 下放原始文件（及 glTF/OBJ 的贴图、.bin、.mtl 等附属文件）。
 * 规则与 iOS ModelStorage.importFiles 相同：只有一个模型文件时其他文件都当作附属资源；多个模型文件各自导入；ZIP 自动解压挑主模型。
 */
class ModelImporter(val root: File) {
    init { root.mkdirs() }

    fun folder(name: String) = File(root, name)

    /** @param files 用户选中的文件（App 已从 SAF 复制到临时目录，文件名为原始显示名） */
    fun importFiles(files: List<File>): List<ImportedBundle> {
        val zips = ArrayList<File>()
        val rest = ArrayList<File>()
        for (f in files) {
            val kind = FileSniffer.detect(f)
            FileSniffer.validate(f, kind)
            if (kind == FileSniffer.Kind.zip && f.extension.lowercase() != "usdz") zips.add(f) else rest.add(f)
        }
        val bundles = zips.map { importZip(it) }.toMutableList()
        if (rest.isNotEmpty() || bundles.isEmpty()) bundles += importLooseFiles(rest)
        return bundles
    }

    /** 解压 ZIP（如 Tripo / Mixamo 的 FBX 包），保留目录结构以便找到贴图，自动挑选主模型文件。 */
    fun importZip(zip: File): ImportedBundle {
        val folderName = UUID.randomUUID().toString().uppercase()
        val folder = File(root, folderName)
        folder.mkdirs()
        try {
            unzip(zip, folder)
        } catch (e: Exception) {
            folder.deleteRecursively()
            throw SceneLoadException("ZIP 解压失败：${e.message} / Failed to unzip: ${e.message}", e)
        }
        val files = folder.walkTopDown().filter { it.isFile && !it.path.contains("__MACOSX") && !it.name.startsWith(".") }.toList()
        val total = files.sumOf { it.length() }
        val detected = files.map { it to FileSniffer.effectiveFormat(it) }
        for (format in ModelFormat.zipPriority) {
            var main = detected.filter { it.second == format }.map { it.first }.maxByOrNull { it.length() } ?: continue
            if (ModelFormat.of(main) != format) {
                val renamed = File(main.parentFile, main.nameWithoutExtension + "." + format.name)
                if (main.renameTo(renamed)) main = renamed
            }
            val relative = main.canonicalFile.relativeTo(folder.canonicalFile).invariantSeparatorsPath
            return ImportedBundle(folderName, main, relative, format, total)
        }
        folder.deleteRecursively()
        val found = files.map { it.extension.lowercase() }.filter { it.isNotEmpty() }.toSortedSet().joinToString(", ")
        throw SceneLoadException("ZIP 里没有可识别的模型文件（找到：${found.ifEmpty { "无" }}）。 / No model file found in the ZIP (found: ${found.ifEmpty { "nothing" }}).")
    }

    private fun unzip(zip: File, dest: File) {
        val canonicalDest = dest.canonicalPath + File.separator
        fun extract(charset: Charset) {
            ZipFile(zip, charset).use { zf ->
                for (e in zf.entries()) {
                    val out = File(dest, e.name)
                    if (!out.canonicalPath.startsWith(canonicalDest)) throw ZipException("非法路径 / illegal entry: ${e.name}")
                    if (e.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    zf.getInputStream(e).use { input -> out.outputStream().use { input.copyTo(it) } }
                }
            }
        }
        try {
            extract(Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            // Windows 中文压缩包常用 GBK 文件名
            dest.listFiles()?.forEach { it.deleteRecursively() }
            extract(Charset.forName("GBK"))
        }
    }

    private fun importLooseFiles(files: List<File>): List<ImportedBundle> {
        val models = files.filter { FileSniffer.effectiveFormat(it) != null }
        if (models.isEmpty()) {
            val ext = files.firstOrNull()?.extension?.lowercase() ?: ""
            throw SceneLoadException(ModelFormat.unsupportedMessage(ext))
        }
        if (models.size == 1) return listOf(copyBundle(models[0], files.filter { it != models[0] }))
        return models.map { copyBundle(it, emptyList()) }
    }

    private fun copyBundle(main: File, extras: List<File>): ImportedBundle {
        val folderName = UUID.randomUUID().toString().uppercase()
        val folder = File(root, folderName)
        folder.mkdirs()
        val format = FileSniffer.effectiveFormat(main)!!
        // 内容与扩展名不符时，用真实格式的扩展名保存主文件
        val mainName = if (ModelFormat.of(main) == format) main.name else main.nameWithoutExtension.ifEmpty { "model" } + "." + format.name
        var total = 0L
        for (f in listOf(main) + extras) {
            val dest = File(folder, if (f == main) mainName else f.name)
            f.copyTo(dest, overwrite = true)
            total += dest.length()
        }
        return ImportedBundle(folderName, File(folder, mainName), mainName, format, total)
    }

    fun delete(folderName: String) { File(root, folderName).deleteRecursively() }

    /** 复制整个模型文件夹，返回新的文件夹名。 */
    fun duplicate(folderName: String): String {
        val name = UUID.randomUUID().toString().uppercase()
        File(root, folderName).copyRecursively(File(root, name))
        return name
    }
}

/** 按格式加载场景（对应 iOS SceneLoader.load）。 */
object SceneLoader {
    /** @param requireMesh 只含动画的文件（Mixamo「Without Skin」）用 false */
    fun load(file: File, requireMesh: Boolean = true): MScene {
        val format = ModelFormat.of(file) ?: FileSniffer.effectiveFormat(file) ?: throw SceneLoadException(ModelFormat.unsupportedMessage(file.extension))
        val scene = when (format) {
            ModelFormat.glb, ModelFormat.gltf -> GltfLoader.load(file)
            ModelFormat.fbx -> FbxLoader.load(file)
            ModelFormat.obj -> SimpleFormats.loadObj(file)
            ModelFormat.stl -> SimpleFormats.loadStl(file)
            ModelFormat.ply -> SimpleFormats.loadPly(file)
        }
        if (requireMesh && scene.meshNodes().isEmpty()) throw SceneLoadException("文件里没有可显示的场景。 / The file has no displayable geometry.")
        return scene
    }
}
