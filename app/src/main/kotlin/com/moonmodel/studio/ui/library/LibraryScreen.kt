package com.moonmodel.studio.ui.library

import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.moonmodel.studio.core.scene.ModelFormat
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.data.ModelRecord
import com.moonmodel.studio.ui.GlassCard
import com.moonmodel.studio.ui.L
import kotlinx.coroutines.launch

/** 模型库：导入（SAF，多选）、缩略图、搜索、按格式筛选、收藏、重命名、复制、删除、分享。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(container: AppContainer, onOpen: (ModelRecord) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val records by container.library.records.collectAsState()
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<ModelRecord?>(null) }
    var deleting by remember { mutableStateOf<ModelRecord?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importing = L.s("正在导入…", "Importing…")
            runCatching { container.library.import(uris) { importing = L.s("正在导入 $it…", "Importing $it…") } }
                .onSuccess { if (it.size == 1) onOpen(it.first()) }
                .onFailure { Toast.makeText(ctx, it.message ?: it.toString(), Toast.LENGTH_LONG).show() }
            importing = null
        }
    }

    Scaffold(
        topBar = { LargeTopAppBar(title = { Text(L.s("模型库", "Library")) }) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { picker.launch(arrayOf("*/*")) },
                icon = { Icon(Icons.Filled.Add, null) },
                text = { Text(L.s("导入", "Import")) },
                modifier = Modifier.testTag("import"),
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
                placeholder = { Text(L.s("搜索", "Search")) }, shape = RoundedCornerShape(16.dp))
            Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(filter == null, { filter = null }, { Text(L.s("全部", "All")) })
                FilterChip(filter == "★", { filter = "★" }, { Text("★") })
                for (f in listOf(ModelFormat.glb, ModelFormat.fbx, ModelFormat.obj)) FilterChip(filter == f.name, { filter = f.name }, { Text(f.displayName) })
            }
            val shown = records.filter { r ->
                (query.isBlank() || r.name.contains(query, true)) && when (filter) { null -> true; "★" -> r.favorite; "glb" -> r.format == "glb" || r.format == "gltf"; else -> r.format == filter }
            }
            if (records.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.ViewInAr, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(L.s("还没有模型", "No models yet"), style = MaterialTheme.typography.titleLarge)
                    Text(L.s("点「导入」选择 GLB / glTF / FBX / OBJ / STL / PLY / ZIP，或在文件管理器里「用 Moon Studio 打开」。",
                        "Tap Import to pick GLB / glTF / FBX / OBJ / STL / PLY / ZIP, or use \"Open with Moon Studio\" from your file manager."),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            LazyVerticalGrid(GridCells.Adaptive(160.dp), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(shown, key = { it.id }) { r ->
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        GlassCard(Modifier.combinedClickable(onClick = { onOpen(r) }, onLongClick = { menu = true }), padding = PaddingValues(8.dp)) {
                            val thumb = remember(r.id, r.edited, r.score) {
                                container.library.thumbnailFile(r).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path)?.asImageBitmap() }
                            }
                            Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color(0xFF171A24), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
                                if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                                else Icon(Icons.Filled.ViewInAr, null, tint = Color.White)
                                if (r.favorite) Icon(Icons.Filled.Star, null, Modifier.align(Alignment.TopEnd).padding(6.dp), tint = Color(0xFFFFC94D))
                            }
                            Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                            Text("${r.format.uppercase()} · %,d △ · ${r.bones} ✦ · ${r.score}".format(r.triangles) + if (r.edited) L.s(" · 已编辑", " · edited") else "",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(if (r.favorite) L.s("取消收藏", "Unfavorite") else L.s("收藏", "Favorite")) }, { container.library.toggleFavorite(r); menu = false })
                            DropdownMenuItem({ Text(L.s("重命名", "Rename")) }, { renaming = r; menu = false })
                            DropdownMenuItem({ Text(L.s("复制", "Duplicate")) }, { container.library.duplicate(r); menu = false })
                            DropdownMenuItem({ Text(L.s("分享原始文件", "Share original")) }, {
                                menu = false
                                scope.launch {
                                    val f = container.library.exportOriginal(r)
                                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("application/octet-stream")
                                        .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    ctx.startActivity(android.content.Intent.createChooser(send, L.s("分享", "Share")))
                                }
                            })
                            DropdownMenuItem({ Text(L.s("删除", "Delete"), color = MaterialTheme.colorScheme.error) }, { deleting = r; menu = false })
                        }
                    }
                }
            }
        }
    }

    importing?.let { msg ->
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(L.s("导入", "Import")) },
            text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Text("  $msg") } })
    }
    renaming?.let { r ->
        var name by remember(r.id) { mutableStateOf(r.name) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text(L.s("重命名", "Rename")) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton({ container.library.rename(r, name); renaming = null }) { Text("OK") } },
            dismissButton = { TextButton({ renaming = null }) { Text(L.s("取消", "Cancel")) } })
    }
    deleting?.let { r ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(L.s("删除「${r.name}」？", "Delete \"${r.name}\"?")) },
            text = { Text(L.s("模型文件和编辑副本都会被删除。", "The model files and the edited copy will be deleted.")) },
            confirmButton = { TextButton({ container.library.delete(r); deleting = null }) { Text(L.s("删除", "Delete"), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton({ deleting = null }) { Text(L.s("取消", "Cancel")) } })
    }
}
