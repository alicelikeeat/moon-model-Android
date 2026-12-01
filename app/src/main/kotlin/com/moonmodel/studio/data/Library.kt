package com.moonmodel.studio.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import com.moonmodel.studio.core.scene.GlbExporter
import com.moonmodel.studio.core.scene.MScene
import com.moonmodel.studio.core.scene.ModelFormat
import com.moonmodel.studio.core.scene.ModelImporter
import com.moonmodel.studio.core.scene.SceneAnalyzer
import com.moonmodel.studio.core.scene.SceneLoader
import com.moonmodel.studio.core.scene.TargetProfile
import com.moonmodel.studio.core.scene.Thumbnailer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class ModelRecord(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val format: String,
    val folderName: String,
    val mainRelativePath: String,
    val fileSize: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val favorite: Boolean = false,
    val edited: Boolean = false,
    val notes: String = "",
    val tags: List<String> = emptyList(),
    val triangles: Int = 0,
    val bones: Int = 0,
    val animations: Int = 0,
    val score: Int = 0,
) {
    val modelFormat: ModelFormat? get() = ModelFormat.ofExtension(format)
}

/** 模型库：filesDir/Models/<uuid>/ 存文件，filesDir/library.json 存记录（对应 iOS ModelStorage + SwiftData）。 */
class LibraryRepository(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val indexFile = File(context.filesDir, "library.json")
    val root = File(context.filesDir, "Models").also { it.mkdirs() }
    val importer = ModelImporter(root)

    private val _records = MutableStateFlow(load())
    val records: StateFlow<List<ModelRecord>> = _records

    private fun load(): List<ModelRecord> = runCatching {
        json.decodeFromString(ListSerializer(ModelRecord.serializer()), indexFile.readText())
    }.getOrDefault(emptyList()).filter { File(root, it.folderName).exists() }

    @Synchronized
    private fun persist(list: List<ModelRecord>) {
        _records.value = list
        val tmp = File(indexFile.path + ".tmp")
        tmp.writeText(json.encodeToString(ListSerializer(ModelRecord.serializer()), list))
        tmp.renameTo(indexFile)
    }

    fun record(id: String) = _records.value.firstOrNull { it.id == id }

    fun update(id: String, f: (ModelRecord) -> ModelRecord) = persist(_records.value.map { if (it.id == id) f(it) else it })

    fun folder(r: ModelRecord) = File(root, r.folderName)
    fun originalFile(r: ModelRecord) = File(folder(r), r.mainRelativePath)
    fun workingFile(r: ModelRecord) = File(folder(r), WORKING_FILE)
    fun thumbnailFile(r: ModelRecord) = File(folder(r), "thumbnail.png")

    /** 有编辑副本时加载副本，否则加载原始文件。 */
    fun currentFile(r: ModelRecord): File = if (r.edited && workingFile(r).exists()) workingFile(r) else originalFile(r)

    private fun displayName(uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { return it }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "model"
    }

    /** 从 SAF / 「用 Moon Studio 打开」导入：先复制到临时目录（保留原文件名），再按内容识别格式。 */
    suspend fun import(uris: List<Uri>, progress: (String) -> Unit = {}): List<ModelRecord> = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "import-${UUID.randomUUID()}").also { it.mkdirs() }
        try {
            val files = uris.map { uri ->
                val name = displayName(uri).replace("/", "_").ifEmpty { "model" }
                progress(name)
                val f = File(staging, name)
                context.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                    ?: throw IllegalStateException("无法读取「$name」 / Can't read \"$name\"")
                f
            }
            val bundles = importer.importFiles(files)
            val created = bundles.map { b ->
                progress(b.mainFile.name)
                var rec = ModelRecord(
                    name = b.mainFile.nameWithoutExtension, format = b.format.name, folderName = b.folderName,
                    mainRelativePath = b.mainRelativePath, fileSize = b.size,
                )
                runCatching {
                    val scene = SceneLoader.load(b.mainFile)
                    rec = withStats(rec, scene)
                    writeThumbnail(rec, scene)
                }
                rec
            }
            persist(created + _records.value)
            created
        } finally {
            staging.deleteRecursively()
        }
    }

    /** 读取只用来提供动画的文件（FBX / GLB / ZIP，可以没有网格）。 */
    suspend fun loadAnimationSource(uri: Uri): MScene = withContext(Dispatchers.IO) {
        val staging = File(context.cacheDir, "anim-${UUID.randomUUID()}").also { it.mkdirs() }
        try {
            val f = File(staging, displayName(uri).replace("/", "_").ifEmpty { "animation" })
            context.contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } }
                ?: throw IllegalStateException("无法读取文件 / Can't read the file")
            val kind = com.moonmodel.studio.core.scene.FileSniffer.detect(f)
            com.moonmodel.studio.core.scene.FileSniffer.validate(f, kind)
            val main = if (kind == com.moonmodel.studio.core.scene.FileSniffer.Kind.zip) {
                ModelImporter(File(staging, "x")).importZip(f).mainFile
            } else {
                val fmt = com.moonmodel.studio.core.scene.FileSniffer.effectiveFormat(f)
                    ?: throw com.moonmodel.studio.core.scene.SceneLoadException(ModelFormat.unsupportedMessage(f.extension))
                if (ModelFormat.of(f) == fmt) f else File(staging, f.nameWithoutExtension + "." + fmt.name).also { f.renameTo(it) }
            }
            SceneLoader.load(main, requireMesh = false)
        } finally {
            staging.deleteRecursively()
        }
    }

    fun withStats(r: ModelRecord, scene: MScene, profile: TargetProfile = TargetProfile.mobile): ModelRecord {
        val rep = SceneAnalyzer.analyze(scene, profile)
        return r.copy(triangles = rep.triangles, bones = rep.bones, animations = rep.animations, score = rep.score)
    }

    fun writeThumbnail(r: ModelRecord, scene: MScene) {
        val size = 256
        val px = Thumbnailer.render(scene, size, size)
        val bmp = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        thumbnailFile(r).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun rename(r: ModelRecord, name: String) = update(r.id) { it.copy(name = name.trim().ifEmpty { it.name }) }
    fun toggleFavorite(r: ModelRecord) = update(r.id) { it.copy(favorite = !it.favorite) }

    fun delete(r: ModelRecord) {
        importer.delete(r.folderName)
        persist(_records.value.filter { it.id != r.id })
    }

    fun duplicate(r: ModelRecord): ModelRecord {
        val folder = importer.duplicate(r.folderName)
        val copy = r.copy(id = UUID.randomUUID().toString(), name = r.name + " 副本", folderName = folder, createdAt = System.currentTimeMillis())
        persist(listOf(copy) + _records.value)
        return copy
    }

    /** 编辑结果另存为 edited.glb，原始文件不会被覆盖。 */
    suspend fun saveEdited(r: ModelRecord, scene: MScene) = withContext(Dispatchers.IO) {
        val (bytes, _) = GlbExporter.export(scene)
        val tmp = File(folder(r), "$WORKING_FILE.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(workingFile(r))
        writeThumbnail(r, scene)
        update(r.id) { withStats(it.copy(edited = true), scene) }
    }

    suspend fun revert(r: ModelRecord) = withContext(Dispatchers.IO) {
        workingFile(r).delete()
        runCatching { writeThumbnail(r, SceneLoader.load(originalFile(r))) }
        update(r.id) { it.copy(edited = false) }
    }

    /** 导出到 cache/exports，用于分享。 */
    suspend fun exportGlb(name: String, scene: MScene): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").also { it.mkdirs() }
        val f = File(dir, safeName(name) + ".glb")
        f.writeBytes(GlbExporter.export(scene).first)
        f
    }

    /** 分享原始文件（整个文件夹打成 zip 以保留贴图 / .bin）。 */
    suspend fun exportOriginal(r: ModelRecord): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "exports").also { it.mkdirs() }
        val main = originalFile(r)
        val folder = folder(r)
        val others = folder.walkTopDown().filter { it.isFile && it != main && it.name != WORKING_FILE && it.name != "thumbnail.png" }.toList()
        if (others.isEmpty()) {
            File(dir, main.name).also { main.copyTo(it, overwrite = true) }
        } else {
            val zip = File(dir, safeName(r.name) + ".zip")
            java.util.zip.ZipOutputStream(zip.outputStream()).use { zos ->
                for (f in listOf(main) + others) {
                    zos.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(folder).invariantSeparatorsPath))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            zip
        }
    }

    companion object {
        const val WORKING_FILE = "edited.glb"
        fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "-").ifBlank { "model" }
    }
}
