package com.moonmodel.studio.ui.video

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.moonmodel.studio.core.motion.BodyPoint
import com.moonmodel.studio.core.motion.MotionToMove
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.ui.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 看视频模仿动作：选视频 → 截取片段 → 逐帧 3D 姿态 → 换算成 Moon Action 招式 → 打开编辑器微调。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoImitationScreen(onBack: () -> Unit, onCreated: (MAMove) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var uri by remember { mutableStateOf<Uri?>(null) }
    var duration by remember { mutableStateOf(0.0) }
    var range by remember { mutableStateOf(0f..1f) }
    var fps by remember { mutableStateOf(30.0) }
    var mirror by remember { mutableStateOf(false) }
    var extractBody by remember { mutableStateOf(true) }
    var tolerance by remember { mutableStateOf(0.12f) }
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var progress by remember { mutableStateOf<Double?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<PoseExtractor.Result?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u: Uri? ->
        if (u != null) { uri = u; result = null; error = null }
    }
    LaunchedEffect(uri) {
        val u = uri ?: return@LaunchedEffect
        duration = withContext(Dispatchers.IO) { PoseExtractor.duration(ctx, u) }
        range = 0f..minOf(duration.toFloat(), 3f).coerceAtLeast(0.1f)
    }
    LaunchedEffect(uri, range.start) {
        val u = uri ?: return@LaunchedEffect
        preview = withContext(Dispatchers.IO) { PoseExtractor.thumbnail(ctx, u, range.start.toDouble()) }
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text(L.s("看视频模仿", "Learn from video")) }, navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(L.s("60 fps 慢动作、全身入镜、侧面或 45° 角拍摄效果最好。识别在手机上完成，不上传、不联网。",
                "Best with 60 fps, full body in frame, shot from the side or 45°. Runs on device; nothing is uploaded."),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton({ picker.launch("video/*") }) { Text(if (uri == null) L.s("选择视频", "Choose a video") else L.s("换一个视频", "Choose another video")) }
            preview?.let { bmp ->
                Box(Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)) {
                    Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    // 识别后在首帧上叠加骨架
                    result?.image?.firstOrNull { it != null }?.let { pts ->
                        val r = result!!
                        Canvas(Modifier.fillMaxSize()) {
                            val sx = size.width / r.width; val sy = size.height / r.height
                            val bones = listOf(BodyPoint.shoulderL to BodyPoint.elbowL, BodyPoint.elbowL to BodyPoint.wristL, BodyPoint.shoulderR to BodyPoint.elbowR,
                                BodyPoint.elbowR to BodyPoint.wristR, BodyPoint.hipL to BodyPoint.kneeL, BodyPoint.kneeL to BodyPoint.ankleL,
                                BodyPoint.hipR to BodyPoint.kneeR, BodyPoint.kneeR to BodyPoint.ankleR, BodyPoint.shoulderL to BodyPoint.shoulderR, BodyPoint.hipL to BodyPoint.hipR)
                            for ((a, b) in bones) {
                                val p = pts!![a] ?: continue; val q = pts[b] ?: continue
                                drawLine(Color(0xFF39C5E8), Offset(p.first * sx, p.second * sy), Offset(q.first * sx, q.second * sy), 5f)
                            }
                        }
                    }
                }
            }
            if (uri != null && duration > 0) {
                Text(L.s("片段 %.2f – %.2f s（共 %.1f s）", "Clip %.2f – %.2f s (of %.1f s)").format(range.start, range.endInclusive, duration))
                RangeSlider(range, { range = it }, valueRange = 0f..duration.toFloat())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (f in listOf(15.0, 30.0, 60.0)) FilterChip(fps == f, { fps = f }, { Text("${f.toInt()} fps") })
                }
                Row(verticalAlignment = Alignment.CenterVertically) { Text(L.s("左右镜像", "Mirror left/right"), Modifier.weight(1f)); Switch(mirror, { mirror = it }) }
                Row(verticalAlignment = Alignment.CenterVertically) { Text(L.s("提取身体位移（冲刺 / 跳起）", "Extract body movement (dash / jump)"), Modifier.weight(1f)); Switch(extractBody, { extractBody = it }) }
                Text(L.s("精简程度 %.2f（越大关键帧越少）", "Simplification %.2f (higher = fewer keys)").format(tolerance))
                Slider(tolerance, { tolerance = it }, valueRange = 0.04f..0.4f)
                Button(enabled = progress == null, onClick = {
                    val u = uri ?: return@Button
                    error = null
                    job = scope.launch {
                        progress = 0.0
                        try {
                            val r = withContext(Dispatchers.Default) {
                                PoseExtractor.extract(ctx, u, range.start.toDouble(), range.endInclusive.toDouble(), fps) { p -> progress = p }
                            }
                            result = r
                            val out = withContext(Dispatchers.Default) {
                                MotionToMove.build(r.frames, r.times, fps, MotionToMove.Options(mirror = mirror, extractBody = extractBody, tolerance = tolerance, name = L.s("视频招式", "Video move")))
                            }
                            onCreated(out.move)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: e.toString()
                        } finally {
                            progress = null
                        }
                    }
                }) { Text(L.s("识别并生成招式", "Detect and create move")) }
            }
            progress?.let {
                LinearProgressIndicator({ it.toFloat() }, Modifier.fillMaxWidth())
                OutlinedButton({ job?.cancel() }) { Text(L.s("取消", "Cancel")) }
            }
            result?.let { Text(L.s("识别到人体的帧：%.0f%%", "Frames with a body: %.0f%%").format(it.detectedRatio * 100), style = MaterialTheme.typography.labelMedium) }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}
