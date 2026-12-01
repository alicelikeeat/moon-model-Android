package com.moonmodel.studio.ui.viewer

import android.content.Intent
import android.view.SurfaceView
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.ControlCamera
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PhotoSizeSelectLarge
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.moonmodel.studio.core.edit.SceneDocument
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.AxisLock
import com.moonmodel.studio.core.scene.MScene
import com.moonmodel.studio.core.scene.SceneEval
import com.moonmodel.studio.core.scene.SceneLoader
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.data.ModelRecord
import com.moonmodel.studio.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 模型详情：3D 视口 + 手指编辑工具 + 面板（体检 / 节点 / 材质 / 骨骼 / 动画 / AI 优化 / 导出）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelDetailScreen(container: AppContainer, recordId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val record = container.library.records.value.firstOrNull { it.id == recordId }
    var doc by remember { mutableStateOf<SceneDocument?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var frame by remember { mutableIntStateOf(0) }
    var viewer by remember { mutableStateOf<FilamentViewer?>(null) }
    var loadedStructure by remember { mutableIntStateOf(-1) }
    var tab by remember { mutableIntStateOf(0) }
    var showBones by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(recordId) {
        if (record == null) { error = L.s("找不到模型", "Model not found"); return@LaunchedEffect }
        try {
            val scene = withContext(Dispatchers.IO) { SceneLoader.load(container.library.currentFile(record)) }
            val d = SceneDocument(scene, container.settings.profile.value)
            d.onChange = { revision++ }
            doc = d
        } catch (e: Throwable) {
            error = e.message ?: e.toString()
        }
    }

    // 结构变化 → 重新加载到 Filament
    val d = doc
    val v = viewer
    LaunchedEffect(d, v, revision) {
        if (d != null && v != null) {
            v.document = d
            if (loadedStructure != d.structureRevision) {
                v.load(d.scene)
                loadedStructure = d.structureRevision
            } else v.markPoseDirty()
        }
    }

    fun share(file: File, mime: String) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, L.s("分享", "Share")))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(record?.name ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, L.s("返回", "Back")) } },
                actions = {
                    val dd = doc
                    IconButton(enabled = dd?.history?.canUndo == true, onClick = { dd?.undo() }) { Icon(Icons.AutoMirrored.Filled.Undo, L.s("撤销", "Undo")) }
                    IconButton(enabled = dd?.history?.canRedo == true, onClick = { dd?.redo() }) { Icon(Icons.AutoMirrored.Filled.Redo, L.s("重做", "Redo")) }
                    IconButton(enabled = dd?.isEdited == true && record != null, onClick = {
                        val r = record ?: return@IconButton
                        val s = dd ?: return@IconButton
                        scope.launch {
                            busy = L.s("正在保存…", "Saving…")
                            runCatching { container.library.saveEdited(r, s.scene) }
                                .onSuccess { Toast.makeText(ctx, L.s("已保存为 edited.glb（原始文件不变）", "Saved as edited.glb (original kept)"), Toast.LENGTH_SHORT).show() }
                                .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
                            busy = null
                        }
                    }) { Icon(Icons.Filled.Save, L.s("保存", "Save")) }
                    IconButton(enabled = dd != null, onClick = {
                        val s = dd ?: return@IconButton
                        scope.launch {
                            busy = L.s("正在导出 GLB…", "Exporting GLB…")
                            runCatching { container.library.exportGlb(record?.name ?: "model", s.scene) }
                                .onSuccess { share(it, "model/gltf-binary") }
                                .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
                            busy = null
                        }
                    }) { Icon(Icons.Filled.Share, L.s("导出 GLB", "Export GLB")) }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        SurfaceView(c).also { sv ->
                            val fv = FilamentViewer(sv)
                            fv.onPick = { n -> doc?.select(n) }
                            fv.onFrame = { frame++ }
                            viewer = fv
                            fv.start()
                        }
                    },
                )
                DisposableEffect(Unit) { onDispose { viewer?.destroy() } }

                // 叠加层：选中节点的包围框 + 坐标轴、骨骼
                val dd = doc
                val vv = viewer
                if (dd != null && vv != null) {
                    Canvas(Modifier.fillMaxSize()) {
                        if (frame + revision < 0) return@Canvas   // 读取状态：每帧重绘
                        for (n in dd.selection) {
                            val b = SceneEval.worldBounds(n) ?: continue
                            val corners = (0 until 8).map { i ->
                                Vec3(if (i and 1 == 0) b.min.x else b.max.x, if (i and 2 == 0) b.min.y else b.max.y, if (i and 4 == 0) b.min.z else b.max.z)
                            }.map { vv.project(it) }
                            val edges = listOf(0 to 1, 2 to 3, 4 to 5, 6 to 7, 0 to 2, 1 to 3, 4 to 6, 5 to 7, 0 to 4, 1 to 5, 2 to 6, 3 to 7)
                            for ((a, c) in edges) {
                                val p = corners[a] ?: continue; val q = corners[c] ?: continue
                                drawLine(Color(0xFFFFB020), Offset(p.first, p.second), Offset(q.first, q.second), 2f)
                            }
                            val o = n.worldMatrix.translation
                            val len = maxOf(b.size.x, b.size.y, b.size.z) * 0.6f
                            val po = vv.project(o) ?: continue
                            for ((i, col) in listOf(Color(0xFFE5484D), Color(0xFF46A758), Color(0xFF3E63DD)).withIndex()) {
                                val axisVec = when (i) { 0 -> Vec3(len, 0f, 0f); 1 -> Vec3(0f, len, 0f); else -> Vec3(0f, 0f, len) }
                                val pe = vv.project(o + axisVec) ?: continue
                                val locked = dd.axis.index == null || dd.axis.index == i
                                drawLine(col.copy(alpha = if (locked) 1f else 0.3f), Offset(po.first, po.second), Offset(pe.first, pe.second), 6f)
                            }
                        }
                        if (showBones) {
                            for (bone in dd.bones) {
                                val p = vv.project(bone.worldMatrix.translation) ?: continue
                                val parent = bone.parent
                                if (parent != null && parent.isJoint) {
                                    vv.project(parent.worldMatrix.translation)?.let { q ->
                                        drawLine(Color(0xFF7FDBFF), Offset(q.first, q.second), Offset(p.first, p.second), 3f)
                                    }
                                }
                                drawCircle(if (dd.isSelected(bone)) Color(0xFFFFB020) else Color(0xFF7FDBFF), 6f, Offset(p.first, p.second))
                            }
                        }
                    }
                    ToolBar(dd, Modifier.align(Alignment.TopCenter).padding(8.dp))
                    dd.primary?.let { sel ->
                        Surface(Modifier.align(Alignment.BottomStart).padding(8.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.85f)) {
                            Text(sel.name.ifEmpty { "Node" } + if (dd.selection.size > 1) "  +${dd.selection.size - 1}" else "", Modifier.padding(8.dp, 4.dp), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                when {
                    error != null -> Text(error!!, Modifier.align(Alignment.Center).padding(24.dp), color = MaterialTheme.colorScheme.error)
                    doc == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
                busy?.let { msg ->
                    Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(16.dp), tonalElevation = 6.dp) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(24.dp)); Text("  $msg")
                        }
                    }
                }
            }
            val dd = doc
            if (dd != null && record != null) {
                val tabs = listOf(L.s("体检", "Report"), L.s("节点", "Nodes"), L.s("材质", "Materials"), L.s("骨骼", "Bones"), L.s("动画", "Animation"), L.s("AI 优化", "AI optimize"), L.s("文件", "File"))
                ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                    tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
                }
                Box(Modifier.fillMaxWidth().height(300.dp).background(MaterialTheme.colorScheme.surface)) {
                    when (tab) {
                        0 -> ReportPanel(dd, container, revision)
                        1 -> NodesPanel(dd, revision)
                        2 -> MaterialsPanel(dd, revision)
                        3 -> BonesPanel(dd, revision, showBones) { showBones = it }
                        4 -> AnimationPanel(viewer, dd, container, revision)
                        5 -> OptimizePanel(dd, container, revision)
                        6 -> FilePanel(container, record, dd, revision, onShare = ::share, onReverted = {
                            scope.launch {
                                val r = container.library.record(record.id) ?: return@launch
                                val scene = withContext(Dispatchers.IO) { SceneLoader.load(container.library.currentFile(r)) }
                                val nd = SceneDocument(scene, container.settings.profile.value)
                                nd.onChange = { revision++ }
                                loadedStructure = -1
                                doc = nd
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolBar(doc: SceneDocument, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f)) {
        Row(Modifier.padding(4.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            val icons: Map<SceneDocument.Tool, ImageVector> = mapOf(
                SceneDocument.Tool.view to Icons.Filled.PanTool, SceneDocument.Tool.move to Icons.Filled.OpenWith,
                SceneDocument.Tool.rotate to Icons.Filled.Rotate90DegreesCcw, SceneDocument.Tool.scale to Icons.Filled.PhotoSizeSelectLarge,
            )
            for (t in SceneDocument.Tool.entries) {
                FilterChip(selected = doc.tool == t, onClick = { doc.tool = t; doc.markEditedNoop() }, label = { Text(L.s(t.title, t.titleEn)) },
                    leadingIcon = { Icon(icons[t] ?: Icons.Filled.ControlCamera, null, Modifier.size(16.dp)) })
            }
            if (doc.tool != SceneDocument.Tool.view) {
                for (a in AxisLock.entries) {
                    FilterChip(selected = doc.axis == a, onClick = { doc.axis = a; doc.markEditedNoop() }, label = { Text(if (a == AxisLock.free) L.s("自由", "Free") else a.name.uppercase()) })
                }
            }
        }
    }
}

/** 只为触发重绘（工具 / 轴切换不算编辑）。 */
fun SceneDocument.markEditedNoop() { statusMessage = statusMessage; onChange?.invoke() }
