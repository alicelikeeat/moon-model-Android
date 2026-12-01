package com.moonmodel.studio.ui.viewer

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moonmodel.studio.core.ai.ClaudeService
import com.moonmodel.studio.core.edit.SceneDocument
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.scene.LocalAdvisor
import com.moonmodel.studio.core.scene.MNode
import com.moonmodel.studio.core.scene.OptimizationAction
import com.moonmodel.studio.core.scene.TargetProfile
import com.moonmodel.studio.data.AndroidImageCodec
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.data.ModelRecord
import com.moonmodel.studio.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
private fun Stat(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun ReportPanel(doc: SceneDocument, container: AppContainer, rev: Int) {
    val r = doc.report
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp).background(scoreColor(r.score), CircleShape), contentAlignment = Alignment.Center) {
                Text("${r.score}", style = MaterialTheme.typography.titleLarge, color = Color.White)
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(L.s("体检评分", "Health score") + " · rev $rev".takeIf { false }.orEmpty(), style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (p in TargetProfile.entries) {
                        FilterChip(selected = doc.profile == p, onClick = { container.settings.setProfile(p); doc.reanalyze(p) }, label = { Text(L.s(p.title, p.titleEn)) })
                    }
                }
            }
        }
        Spacer(Modifier.size(8.dp))
        Stat(L.s("三角面", "Triangles"), "%,d".format(r.triangles))
        Stat(L.s("顶点", "Vertices"), "%,d".format(r.vertices))
        Stat(L.s("网格 / Draw Call", "Meshes / draw calls"), "${r.meshes} / ${r.drawCalls}")
        Stat(L.s("材质（重复）", "Materials (duplicates)"), "${r.materials} (${r.duplicateMaterials})")
        Stat(L.s("贴图 / 最大边 / 显存", "Textures / max edge / memory"), "${r.textures} / ${r.maxTextureSize}px / ${r.textureMemoryMB} MB")
        Stat(L.s("骨骼 / 蒙皮网格 / 每顶点影响", "Bones / skinned / influences"), "${r.bones} / ${r.skinnedMeshes} / ${r.maxInfluences}")
        Stat(L.s("变形目标", "Morph targets"), "${r.morphTargets}")
        Stat(L.s("动画", "Animations"), if (r.animationNames.isEmpty()) "0" else r.animationNames.joinToString())
        Stat(L.s("尺寸 (m)", "Size (m)"), r.sizeMeters.joinToString(" × "))
        Stat(L.s("节点 / 空节点", "Nodes / empty"), "${r.nodes} / ${r.emptyNodes}")
        Spacer(Modifier.size(8.dp))
        for (issue in r.issues) {
            val col = when (issue.severity) { "critical" -> MaterialTheme.colorScheme.error; "warning" -> Color(0xFFE6A23C); else -> MaterialTheme.colorScheme.primary }
            Text("● " + issue.title, color = col, style = MaterialTheme.typography.titleSmall)
            Text(issue.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 14.dp, bottom = 6.dp))
        }
    }
}

private fun scoreColor(s: Int) = when { s >= 85 -> Color(0xFF2E9E5B); s >= 60 -> Color(0xFFE6A23C); else -> Color(0xFFD9534F) }

@Composable
fun NodesPanel(doc: SceneDocument, rev: Int) {
    val rows = remember(rev) {
        val out = ArrayList<Pair<MNode, Int>>()
        fun walk(n: MNode, depth: Int) { out.add(n to depth); n.children.forEach { walk(it, depth + 1) } }
        doc.scene.roots.forEach { walk(it, 0) }
        out
    }
    Column(Modifier.fillMaxSize()) {
        val sel = doc.primary
        if (sel != null) {
            TransformEditor(doc, sel, rev)
            Row(Modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                AssistChip(onClick = { doc.toggleHidden(doc.selection) }, label = { Text(if (sel.hidden) L.s("显示", "Show") else L.s("隐藏", "Hide")) },
                    leadingIcon = { Icon(if (sel.hidden) Icons.Filled.Visibility else Icons.Filled.VisibilityOff, null) })
                AssistChip(onClick = { doc.duplicate(doc.selection) }, label = { Text(L.s("复制", "Duplicate")) }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) })
                AssistChip(onClick = { doc.deleteSelection() }, label = { Text(L.s("删除", "Delete")) }, leadingIcon = { Icon(Icons.Filled.Delete, null) })
                AssistChip(onClick = { doc.resetTransform(doc.selection) }, label = { Text(L.s("重置", "Reset")) })
            }
            HorizontalDivider()
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows) { (n, depth) ->
                val selected = doc.isSelected(n)
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .clickable { doc.select(n, additive = doc.selection.isNotEmpty() && doc.tool != SceneDocument.Tool.view && false) }
                        .padding(start = (12 + depth * 14).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val kind = when { n.mesh != null && n.skin != null -> "◆"; n.mesh != null -> "■"; n.isJoint -> "✦"; else -> "○" }
                    Text("$kind ${n.name.ifEmpty { "Node" }}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (n.hidden) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface)
                    Checkbox(checked = selected, onCheckedChange = { doc.select(n, additive = true) })
                }
            }
        }
    }
}

@Composable
private fun TransformEditor(doc: SceneDocument, n: MNode, rev: Int) {
    @Suppress("UNUSED_VARIABLE") val r = rev
    val e = doc.eulerDegrees(n)
    Column(Modifier.padding(8.dp)) {
        AxisSliders(L.s("位置", "Position"), n.translation, -5f..5f) { doc.setTransform(n, t = it, key = "t") }
        AxisSliders(L.s("旋转 °", "Rotation °"), e, -180f..180f) { doc.setTransform(n, eulerDegrees = it, key = "r") }
        AxisSliders(L.s("缩放", "Scale"), n.scale, 0.01f..5f) { doc.setTransform(n, s = it, key = "s") }
    }
}

@Composable
fun AxisSliders(label: String, value: Vec3, range: ClosedFloatingPointRange<Float>, onChange: (Vec3) -> Unit) {
    Text(label + "  (%.2f, %.2f, %.2f)".format(value.x, value.y, value.z), style = MaterialTheme.typography.labelMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0 until 3) {
            val lo = minOf(range.start, value[i]); val hi = maxOf(range.endInclusive, value[i])
            Slider(value = value[i], onValueChange = { onChange(value.with(i, it)) }, valueRange = lo..hi, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
fun MaterialsPanel(doc: SceneDocument, rev: Int) {
    val materials = remember(rev) { doc.materials() }
    LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
        items(materials) { m ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(22.dp).background(Color(m.baseColor[0].coerceIn(0f, 1f), m.baseColor[1].coerceIn(0f, 1f), m.baseColor[2].coerceIn(0f, 1f)), CircleShape))
                    Text("  " + m.name + (if (m.baseColorTexture != null) L.s("（贴图）", " (textured)") else ""), style = MaterialTheme.typography.titleSmall)
                }
                for ((i, ch) in listOf("R", "G", "B", "A").withIndex()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(ch, Modifier.width(20.dp))
                        Slider(m.baseColor[i], { v -> doc.editMaterial(m, "c$i") { it.baseColor[i] = v; if (i == 3 && v < 0.999f) it.alphaMode = com.moonmodel.studio.core.scene.AlphaMode.BLEND } }, Modifier.weight(1f))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s("金属", "Metal"), Modifier.width(56.dp)); Slider(m.metallic, { v -> doc.editMaterial(m, "m") { it.metallic = v } }, Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s("粗糙", "Rough"), Modifier.width(56.dp)); Slider(m.roughness, { v -> doc.editMaterial(m, "r") { it.roughness = v } }, Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s("自发光", "Emissive"), Modifier.width(56.dp))
                    Slider(m.emissive.x, { v -> doc.editMaterial(m, "e") { it.emissive = Vec3(v) } }, Modifier.weight(1f))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.s("双面", "Double-sided"), Modifier.weight(1f)); Switch(m.doubleSided, { v -> doc.editMaterial(m, "d") { it.doubleSided = v } })
                    Text(L.s("  无光照", "  Unlit"), Modifier.weight(1f)); Switch(m.unlit, { v -> doc.editMaterial(m, "u") { it.unlit = v } })
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun BonesPanel(doc: SceneDocument, rev: Int, showBones: Boolean, onShowBones: (Boolean) -> Unit) {
    val bones = remember(rev) { doc.bones }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(L.s("显示骨骼（${bones.size} 根）", "Show bones (${bones.size})"), Modifier.weight(1f))
            Switch(showBones, onShowBones)
            TextButton(onClick = { doc.resetPose() }) { Text(L.s("重置姿态", "Reset pose")) }
        }
        val sel = doc.primary?.takeIf { it in bones }
        if (sel != null) {
            Text(sel.name, style = MaterialTheme.typography.titleSmall)
            AxisSliders(L.s("相对绑定姿态 °", "Offset from bind pose °"), doc.poseOffset(sel), -180f..180f) { doc.setPoseOffset(sel, it) }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(bones) { b ->
                var depth = 0
                var p = b.parent
                while (p != null && p.isJoint) { depth++; p = p.parent }
                Text("✦ " + b.name, Modifier.fillMaxWidth().clickable { doc.select(b); onShowBones(true) }
                    .background(if (doc.isSelected(b)) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .padding(start = (8 + depth * 10).dp, top = 4.dp, bottom = 4.dp), maxLines = 1)
            }
        }
    }
}

@Composable
fun AnimationPanel(viewer: FilamentViewer?, doc: SceneDocument, container: AppContainer, rev: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val names = remember(rev, doc.structureRevision) { doc.scene.animations.map { it.name } }
    var playing by remember { mutableStateOf(viewer?.playingAnimation) }
    var speed by remember { mutableStateOf(viewer?.animationSpeed ?: 1f) }
    var loop by remember { mutableStateOf(viewer?.loopAnimation ?: true) }
    var importing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            runCatching {
                val source = container.library.loadAnimationSource(uri)
                doc.addAnimations(source)
            }.onSuccess { r ->
                viewer?.playingAnimation = null; playing = null
                val msg = L.s("加入了 ${r.added.size} 段动画（${r.matchedNodes}/${r.animatedNodes} 个骨骼对上）", "Added ${r.added.size} clips (${r.matchedNodes}/${r.animatedNodes} bones matched)") +
                    if (r.translationScale != 1f) L.s("，单位换算 ×%.3g", ", units ×%.3g").format(r.translationScale) else ""
                Toast.makeText(ctx, msg + L.s("。记得保存或导出 GLB。", ". Save or export GLB to keep it."), Toast.LENGTH_LONG).show()
            }.onFailure { Toast.makeText(ctx, it.message ?: it.toString(), Toast.LENGTH_LONG).show() }
            importing = false
        }
    }
    Column(Modifier.fillMaxSize().padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = !importing, onClick = { picker.launch(arrayOf("*/*")) }) {
                Text(if (importing) L.s("正在导入…", "Importing…") else L.s("导入动画到模型", "Add animation to model"))
            }
        }
        Text(L.s("选一个同一套骨骼的动画文件：Mixamo「Without Skin」FBX、ZIP 或另一个 GLB，按骨骼名字对应。",
            "Pick an animation for the same rig: a Mixamo \"Without Skin\" FBX, a ZIP or another GLB. Bones are matched by name."),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (names.isEmpty()) Text(L.s("这个模型还没有动画。", "This model has no animations yet."))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(L.s("速度 %.1f×", "Speed %.1f×").format(speed), Modifier.width(96.dp))
            Slider(speed, { speed = it; viewer?.animationSpeed = it }, Modifier.weight(1f), valueRange = 0.1f..2f)
            Text(L.s(" 循环", " Loop")); Switch(loop, { loop = it; viewer?.loopAnimation = it })
        }
        LazyColumn {
            items(names.withIndex().toList()) { (i, name) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name + "  (%.1fs)".format(doc.scene.animations.getOrNull(i)?.let { it.duration - it.startTime } ?: 0f), Modifier.weight(1f))
                    IconButton(onClick = {
                        if (playing == i) { viewer?.playingAnimation = null; playing = null }
                        else { viewer?.animationTime = 0f; viewer?.playingAnimation = i; playing = i }
                    }) { Icon(if (playing == i) Icons.Filled.Pause else Icons.Filled.PlayArrow, null) }
                    IconButton(onClick = { viewer?.playingAnimation = null; viewer?.animationTime = 0f; viewer?.markPoseDirty(); playing = null }) { Icon(Icons.Filled.Stop, null) }
                    IconButton(onClick = { viewer?.playingAnimation = null; playing = null; doc.removeAnimation(i) }) { Icon(Icons.Filled.Delete, L.s("删除", "Delete")) }
                }
            }
        }
    }
}

@Composable
fun OptimizePanel(doc: SceneDocument, container: AppContainer, rev: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var goal by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf<String?>(null) }
    var modelUsed by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    val actions = remember { mutableStateListOf<OptimizationAction>() }
    var log by remember { mutableStateOf<List<String>>(emptyList()) }
    @Suppress("UNUSED_VARIABLE") val r = rev

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
        OutlinedTextField(goal, { goal = it }, Modifier.fillMaxWidth(), label = { Text(L.s("优化目标（可选）", "Goal (optional)")) }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            Button(enabled = !loading, onClick = {
                val key = container.settings.apiKey()
                if (key.isBlank()) { Toast.makeText(ctx, L.s("请先在设置里填写 Anthropic API Key", "Add your Anthropic API key in Settings first"), Toast.LENGTH_LONG).show(); return@Button }
                loading = true
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { ClaudeService.plan(key, doc.report, doc.profile, goal, container.settings.model.value) } }
                        .onSuccess { p -> summary = p.summary; modelUsed = p.modelUsed; actions.clear(); actions.addAll(p.actions) }
                        .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
                    loading = false
                }
            }) { Text(if (loading) L.s("Claude 思考中…", "Claude is thinking…") else L.s("问 Claude", "Ask Claude")) }
            OutlinedButton(onClick = {
                val p = LocalAdvisor.plan(doc.report, doc.profile)
                summary = p.summary; modelUsed = p.modelUsed; actions.clear(); actions.addAll(p.actions)
            }) { Text(L.s("本地规则", "Local rules")) }
        }
        summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium); Text(modelUsed, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline) }
        actions.forEachIndexed { i, a ->
            Column(Modifier.padding(vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(a.enabled, { actions[i] = a.copy(enabled = it) })
                    Column(Modifier.weight(1f)) {
                        Text(L.s(a.kind.title, a.kind.titleEn) + "  " + a.kind.describe(a.value), style = MaterialTheme.typography.titleSmall)
                        Text(a.reason, style = MaterialTheme.typography.bodySmall)
                    }
                }
                a.kind.valueRange?.let { range ->
                    Slider(a.value.toFloat(), { actions[i] = a.copy(value = it.toDouble()) }, valueRange = range.start.toFloat()..range.endInclusive.toFloat())
                }
            }
        }
        if (actions.isNotEmpty()) {
            Button(onClick = {
                val before = doc.report.score
                log = doc.apply(actions.toList(), AndroidImageCodec) + L.s("评分 $before → ${doc.report.score}", "Score $before → ${doc.report.score}")
            }) { Text(L.s("执行选中的动作", "Apply selected actions")) }
        }
        for (line in log) Text("✓ $line", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun FilePanel(container: AppContainer, record: ModelRecord, doc: SceneDocument, rev: Int, onShare: (File, String) -> Unit, onReverted: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var name by remember(record.id) { mutableStateOf(record.name) }
    @Suppress("UNUSED_VARIABLE") val r = rev
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(L.s("名称", "Name")) }, singleLine = true,
            trailingIcon = { TextButton(onClick = { container.library.rename(record, name) }) { Text(L.s("改名", "Rename")) } })
        Stat(L.s("格式", "Format"), record.format.uppercase())
        Stat(L.s("文件", "File"), record.mainRelativePath)
        Stat(L.s("大小", "Size"), "%.2f MB".format(record.fileSize / 1_048_576.0))
        Stat(L.s("编辑副本", "Edited copy"), if (container.library.record(record.id)?.edited == true) "edited.glb" else "—")
        Spacer(Modifier.size(8.dp))
        Button(onClick = { scope.launch { runCatching { container.library.exportGlb(record.name, doc.scene) }.onSuccess { onShare(it, "model/gltf-binary") } } }) {
            Text(L.s("导出 GLB（网格 / 材质 / 贴图 / 骨骼 / 动画）", "Export GLB (meshes, materials, textures, skin, animation)"))
        }
        OutlinedButton(onClick = { scope.launch { runCatching { container.library.exportOriginal(record) }.onSuccess { onShare(it, "application/octet-stream") } } }) {
            Text(L.s("分享原始文件", "Share original file"))
        }
        if (container.library.record(record.id)?.edited == true) {
            OutlinedButton(onClick = {
                scope.launch {
                    container.library.revert(record)
                    Toast.makeText(ctx, L.s("已还原为原始文件", "Reverted to the original"), Toast.LENGTH_SHORT).show()
                    onReverted()
                }
            }) { Text(L.s("还原为原始文件", "Revert to original")) }
        }
    }
}
