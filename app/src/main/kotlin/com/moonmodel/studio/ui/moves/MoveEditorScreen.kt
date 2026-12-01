package com.moonmodel.studio.ui.moves

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.moves.AxisLock
import com.moonmodel.studio.core.moves.MACategory
import com.moonmodel.studio.core.moves.MAEase
import com.moonmodel.studio.core.moves.MAHitReact
import com.moonmodel.studio.core.moves.MAJoint
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.core.moves.Mannequin
import com.moonmodel.studio.core.moves.MoveEditorModel
import com.moonmodel.studio.core.moves.TargetDummy
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.ui.L
import com.moonmodel.studio.ui.viewer.AxisSliders
import kotlin.math.abs

/** 打击动作编辑器：人台 + 时间轴 + 关键帧 + 缓动 + 命中帧 / 受击反应 / 顿帧 / 震屏，导出 .moonmove / .moonmoves。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoveEditorScreen(container: AppContainer, initial: MAMove, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var rev by remember { mutableIntStateOf(0) }
    val model = remember(initial) { MoveEditorModel(initial).also { it.onChange = { rev++ } } }
    val mannequin = remember { Mannequin() }
    val dummy = remember { TargetDummy() }
    var clock by remember { mutableDoubleStateOf(0.0) }
    var tab by remember { mutableIntStateOf(0) }

    LaunchedEffect(model) {
        model.onImpact = { react, heavy -> dummy.react(react, heavy, clock) }
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.0 else (now - last) / 1e9
                last = now
                clock += dt
                if (model.isPlaying || model.shakeAmount > 0) { model.tick(dt); rev++ }
                dummy.update(clock)
            }
        }
    }

    // 当前姿态写进人偶
    mannequin.apply(model.currentSample())
    if (!model.isPlaying && rev >= 0) { /* 暂停时靶子保持站姿 */ }

    fun share(file: java.io.File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, L.s("发送到 Moon Action", "Send to Moon Action")))
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(model.move.name + if (model.isDirty) " •" else "") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
            actions = {
                IconButton(enabled = model.canUndo, onClick = { model.undo() }) { Icon(Icons.AutoMirrored.Filled.Undo, L.s("撤销", "Undo")) }
                IconButton(enabled = model.canRedo, onClick = { model.redo() }) { Icon(Icons.AutoMirrored.Filled.Redo, L.s("重做", "Redo")) }
                IconButton(onClick = {
                    runCatching { container.moves.save(model.move); model.markSaved() }
                        .onSuccess { Toast.makeText(ctx, L.s("已保存", "Saved"), Toast.LENGTH_SHORT).show() }
                        .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
                }) { Icon(Icons.Filled.Save, L.s("保存", "Save")) }
                IconButton(onClick = {
                    runCatching { container.moves.exportMove(model.move) }.onSuccess { share(it) }
                        .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
                }) { Icon(Icons.Filled.Share, L.s("导出 .moonmove", "Export .moonmove")) }
            },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Box(Modifier.fillMaxWidth().weight(1f).background(Color(0xFF12141C))) {
                MannequinCanvas(
                    model, mannequin, if (model.showDummy) dummy.mannequin else null, rev, model.shakeAmount, Modifier.fillMaxSize(),
                ) { j -> model.selectedJoint = j; rev++ }
                // 工具条
                Surface(Modifier.align(Alignment.TopCenter).padding(8.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.8f)) {
                    Row(Modifier.padding(4.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (t in MoveEditorModel.PoseTool.entries) FilterChip(model.tool == t, { model.tool = t; rev++ }, { Text(L.s(t.title, t.titleEn)) })
                        for (a in AxisLock.entries) FilterChip(model.axis == a, { model.axis = a; rev++ }, { Text(if (a == AxisLock.free) L.s("自由", "Free") else a.name.uppercase()) })
                    }
                }
                model.validationError()?.let { err ->
                    Surface(Modifier.align(Alignment.BottomStart).padding(8.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(err, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            Timeline(model, rev)
            TabRow(tab) {
                listOf(L.s("姿势", "Pose"), L.s("关键帧", "Keys"), L.s("打击感", "Impact"), L.s("招式", "Move")).forEachIndexed { i, t ->
                    Tab(tab == i, { tab = i }, text = { Text(t) })
                }
            }
            Column(Modifier.fillMaxWidth().height(230.dp).verticalScroll(rememberScrollState()).padding(10.dp)) {
                when (tab) {
                    0 -> PosePanel(model, rev)
                    1 -> KeysPanel(model, rev)
                    2 -> ImpactPanel(model, rev)
                    3 -> MetaPanel(model, rev)
                }
            }
        }
    }
}

private fun MoveEditorModel.validationError(): String? = runCatching { move.validate() }.exceptionOrNull()?.message

@Composable
private fun Timeline(model: MoveEditorModel, rev: Int) {
    val total = model.totalDuration
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { if (model.isPlaying) model.pause() else { model.selectKey(null); model.play() } }) {
            Icon(if (model.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow, null)
        }
        var dragKey by remember { mutableIntStateOf(-1) }
        Canvas(
            Modifier.weight(1f).height(56.dp)
                .pointerInput(model) {
                    detectTapGestures { pos ->
                        val t = pos.x / size.width * model.totalDuration
                        val hit = model.move.keys.indices.minByOrNull { abs(model.move.keys[it].t - t) }
                        if (hit != null && abs(model.move.keys[hit].t - t) / model.totalDuration * size.width < 36) model.selectKey(hit)
                        else { model.selectKey(null); model.playhead = t.coerceIn(0.0, model.totalDuration) }
                    }
                }
                .pointerInput(model) {
                    detectDragGestures(onDragStart = { pos ->
                        val t = pos.x / size.width * model.totalDuration
                        val hit = model.move.keys.indices.minByOrNull { abs(model.move.keys[it].t - t) }
                        dragKey = if (hit != null && abs(model.move.keys[hit].t - t) / model.totalDuration * size.width < 36) hit else -1
                        if (dragKey < 0) model.selectKey(null)
                    }, onDragEnd = { dragKey = -1 }) { change, _ ->
                        change.consume()
                        val t = (change.position.x / size.width * model.totalDuration).coerceAtLeast(0.0)
                        if (dragKey >= 0) model.moveKey(dragKey, t) else { model.playhead = t.coerceIn(0.0, model.totalDuration) }
                    }
                },
        ) {
            if (rev < -1) return@Canvas
            val w = size.width
            val h = size.height
            drawRoundRect(Color.White.copy(alpha = 0.06f), size = Size(w, h), cornerRadius = androidx.compose.ui.geometry.CornerRadius(12f))
            // 收势区
            val authored = (model.move.duration / total).toFloat() * w
            drawRect(Color.White.copy(alpha = 0.04f), topLeft = Offset(authored, 0f), size = Size(w - authored, h))
            if (model.move.impact > 0) {
                val x = (model.move.impact / total).toFloat() * w
                drawLine(Color(0xFFE5484D), Offset(x, 0f), Offset(x, h), 4f)
            }
            model.move.keys.forEachIndexed { i, k ->
                val x = (k.t / total).toFloat() * w
                val sel = model.selectedKey == i
                val r = if (sel) 13f else 9f
                val p = Path().apply { moveTo(x, h / 2 - r); lineTo(x + r, h / 2); lineTo(x, h / 2 + r); lineTo(x - r, h / 2); close() }
                drawPath(p, if (k.ease == MAEase.snap) Color(0xFFFF9F0A) else if (sel) Color(0xFF39C5E8) else Color(0xFFB9C8FF))
            }
            val px = (model.playhead / total).toFloat().coerceIn(0f, 1f) * w
            drawLine(Color.White, Offset(px, 0f), Offset(px, h), 2f)
        }
        Text(" %.2fs".format(model.playhead), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(52.dp))
    }
}

@Composable
private fun PosePanel(model: MoveEditorModel, rev: Int) {
    val k = model.selectedKey
    if (k == null) { Text(L.s("在时间轴上选一个关键帧来摆姿势。", "Select a keyframe on the timeline to pose it.")); return }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (j in MAJoint.entries) FilterChip(model.selectedJoint == j, { model.selectedJoint = j; model.selectKey(k) }, { Text(L.s(j.title, j.titleEn)) })
    }
    if (rev < 0) return
    val j = model.selectedJoint
    if (j != null) {
        val v = model.effective(j, k)
        val set = model.move.keys[k].pose.containsKey(j)
        AxisSliders(L.s(j.title, j.titleEn) + if (set) "" else L.s("（沿用上一帧）", " (inherited)"), v, -3.2f..3.2f) { model.setJoint(j, it) }
        Row { AssistChip({ model.clearJoint(j) }, { Text(L.s("沿用上一帧", "Inherit previous")) }) }
    }
    HorizontalDivider()
    AxisSliders(L.s("身体位移 m", "Body offset m"), model.effectiveBody(k), -1.5f..1.5f) { model.setBody(it) }
    AxisSliders(L.s("身体旋转 rad", "Body rotation rad"), model.effectiveRot(k), -6.3f..6.3f) { model.setRot(it) }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        AssistChip({ model.resetKeyToStance() }, { Text(L.s("恢复站姿", "Reset to stance")) })
        AssistChip({ model.mirror() }, { Text(L.s("左右镜像", "Mirror")) })
    }
}

@Composable
private fun KeysPanel(model: MoveEditorModel, rev: Int) {
    if (rev < 0) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        AssistChip({ model.addKey() }, { Text(L.s("在播放头添加", "Add at playhead")) })
        AssistChip({ model.duplicateKey() }, { Text(L.s("复制", "Duplicate")) })
        AssistChip({ model.deleteKey() }, { Text(L.s("删除", "Delete")) })
        AssistChip({ model.setImpactToSelected() }, { Text(L.s("设为命中帧", "Set as impact")) })
    }
    val k = model.selectedKey ?: return
    val key = model.move.keys[k]
    Text(L.s("第 ${k + 1} 帧 · t = %.2f s", "Key ${k + 1} · t = %.2f s").format(key.t), style = MaterialTheme.typography.titleSmall)
    Slider(key.t.toFloat(), { model.moveKey(k, it.toDouble()) }, valueRange = 0.01f..maxOf(1f, (model.move.duration + 0.5).toFloat()))
    Text(L.s("到达这一帧的缓动", "Ease into this key"), style = MaterialTheme.typography.labelMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (e in MAEase.entries) FilterChip(key.ease == e, { model.setEase(e) }, { Text(L.s(e.title, e.titleEn)) })
    }
}

@Composable
private fun ImpactPanel(model: MoveEditorModel, rev: Int) {
    if (rev < 0) return
    val m = model.move
    Text(L.s("受击反应", "Hit reaction"), style = MaterialTheme.typography.labelMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (r in MAHitReact.entries) FilterChip((m.hitReact ?: MAHitReact.head) == r, { model.updateMeta("hitReact") { it.copy(hitReact = r) } }, { Text(L.s(r.title, r.titleEn)) })
    }
    OptionalSlider(L.s("顿帧 s", "Hit-stop s"), m.hitStop, 0f..0.3f) { v -> model.updateMeta("hitStop") { it.copy(hitStop = v?.toDouble()?.let { x -> Math.round(x * 1000) / 1000.0 }) } }
    OptionalSlider(L.s("震屏", "Shake"), m.shake?.toDouble(), 0f..0.3f) { v -> model.updateMeta("shake") { it.copy(shake = v) } }
    Text(L.s("收招时间 %.2f s", "Blend-out %.2f s").format(m.blendOut), style = MaterialTheme.typography.labelMedium)
    Slider(m.blendOut.toFloat(), { v -> model.updateMeta("blendOut") { it.copy(blendOut = Math.round(v * 100) / 100.0) } }, valueRange = 0f..2f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(L.s("打击感预览（蓄力 ×1.3 / 过冲 ×1.18）", "Game juice preview (×1.3 wind-up / ×1.18 overshoot)"), Modifier.weight(1f))
        Switch(model.juice, { model.juice = it })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(L.s("靶子", "Target dummy"), Modifier.weight(1f)); Switch(model.showDummy, { model.showDummy = it; model.selectKey(model.selectedKey) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(L.s("慢放 %.1f×", "Speed %.1f×").format(model.speed), Modifier.width(110.dp))
        Slider(model.speed.toFloat(), { model.speed = it.toDouble(); model.selectKey(model.selectedKey) }, valueRange = 0.1f..1f, modifier = Modifier.weight(1f))
        Text(L.s(" 循环", " Loop")); Switch(model.loopPlayback, { model.loopPlayback = it; model.selectKey(model.selectedKey) })
    }
}

@Composable
private fun OptionalSlider(label: String, value: Double?, range: ClosedFloatingPointRange<Float>, onChange: (Float?) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label + "  " + (value?.let { "%.3f".format(it) } ?: L.s("自动", "auto")), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
        Switch(value != null, { on -> onChange(if (on) (range.start + range.endInclusive) / 4 else null) })
    }
    if (value != null) Slider(value.toFloat(), { onChange(it) }, valueRange = range)
}

@Composable
private fun MetaPanel(model: MoveEditorModel, rev: Int) {
    if (rev < 0) return
    val m = model.move
    var name by remember(m.name) { mutableStateOf(m.name) }
    var id by remember(m.id) { mutableStateOf(m.id) }
    OutlinedTextField(name, { name = it; model.updateMeta("name") { mv -> mv.copy(name = it) } }, Modifier.fillMaxWidth(), label = { Text(L.s("名称", "Name")) }, singleLine = true)
    OutlinedTextField(id, { id = it; model.updateMeta("id") { mv -> mv.copy(id = it) } }, Modifier.fillMaxWidth(), label = { Text("ID") }, singleLine = true)
    Text(L.s("类别", "Category"), style = MaterialTheme.typography.labelMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (c in MACategory.entries) FilterChip(m.category == c, { model.updateMeta("category") { it.copy(category = c) } }, { Text(L.s(c.title, c.titleEn)) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(L.s("停在最后一帧", "Hold last frame"), Modifier.weight(1f)); Switch(m.hold, { v -> model.updateMeta("hold") { it.copy(hold = v) } })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(L.s("循环", "Loop"), Modifier.weight(1f)); Switch(m.loop, { v -> model.updateMeta("loop") { it.copy(loop = v) } })
    }
    Text(L.s("关键帧 ${m.keys.size} 个 · 时长 %.2f s", "${m.keys.size} keys · %.2f s").format(m.duration), style = MaterialTheme.typography.bodySmall)
    @Suppress("UNUSED_VARIABLE") val unused = Vec3.ZERO
}
