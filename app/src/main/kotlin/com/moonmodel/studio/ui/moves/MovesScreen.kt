package com.moonmodel.studio.ui.moves

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.core.moves.MoveEditorModel
import com.moonmodel.studio.core.moves.MovePresets
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.ui.GlassCard
import com.moonmodel.studio.ui.L

/** 招式页：我的招式、83 个 Moon Action 内置模板、新建、导入 .moonmove / .moonmoves、导出招式包、看视频模仿。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MovesScreen(container: AppContainer, onEdit: (MAMove) -> Unit, onVideo: () -> Unit) {
    val ctx = LocalContext.current
    val mine by container.moves.moves.collectAsState()
    var packDialog by remember { mutableStateOf(false) }
    val packSelection = remember { mutableStateListOf<String>() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        for (uri in uris) {
            runCatching { ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
                .mapCatching { container.moves.import(it) }
                .onSuccess { Toast.makeText(ctx, L.s("导入了 ${it.size} 个招式", "Imported ${it.size} moves"), Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
        }
    }

    Scaffold(topBar = {
        LargeTopAppBar(title = { Text(L.s("招式", "Moves")) }, actions = {
            IconButton(onClick = { importer.launch(arrayOf("*/*")) }) { Icon(Icons.Filled.FileOpen, L.s("导入", "Import")) }
            IconButton(enabled = mine.isNotEmpty(), onClick = { packSelection.clear(); packSelection.addAll(mine.map { it.id }); packDialog = true }) {
                Icon(Icons.Filled.Inventory2, L.s("导出招式包", "Export pack"))
            }
        })
    }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip({ onEdit(MoveEditorModel.blank()) }, { Text(L.s("新建三拍招式", "New 3-beat move")) }, leadingIcon = { Icon(Icons.Filled.Add, null) })
                    AssistChip(onVideo, { Text(L.s("看视频模仿", "Learn from video")) }, leadingIcon = { Icon(Icons.Filled.Videocam, null) })
                }
            }
            if (mine.isNotEmpty()) item { Text(L.s("我的招式", "My moves"), style = MaterialTheme.typography.titleMedium) }
            items(mine, key = { "m" + it.id }) { m ->
                GlassCard(Modifier.fillMaxWidth().clickable { onEdit(m) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.name, style = MaterialTheme.typography.titleSmall)
                            Text("${m.id} · ${L.s(m.category.title, m.category.titleEn)} · ${m.keys.size} keys · %.2fs".format(m.duration), style = MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick = {
                            val f = container.moves.exportMove(m)
                            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                        }) { Icon(androidx.compose.material.icons.Icons.Filled.Inventory2, null) }
                        IconButton(onClick = { container.moves.delete(m.id) }) { Icon(Icons.Filled.Delete, null) }
                    }
                }
            }
            item { Text(L.s("Moon Action 内置招式（${MovePresets.moves.size}）", "Moon Action built-ins (${MovePresets.moves.size})"), style = MaterialTheme.typography.titleMedium) }
            items(MovePresets.moves, key = { "p" + it.id }) { m ->
                Row(Modifier.fillMaxWidth().clickable { onEdit(m.copy(id = m.id + "Custom")) }.padding(vertical = 8.dp, horizontal = 4.dp)) {
                    Text(m.name, Modifier.weight(1f))
                    Text("${m.id} · ${L.s(m.category.title, m.category.titleEn)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    if (packDialog) {
        var name by remember { mutableStateOf(L.s("我的招式包", "My move pack")) }
        var fighters by remember { mutableStateOf("*") }
        AlertDialog(onDismissRequest = { packDialog = false }, title = { Text(L.s("导出招式包 .moonmoves", "Export .moonmoves pack")) }, text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text(L.s("包名", "Pack name")) }, singleLine = true)
                OutlinedTextField(fighters, { fighters = it }, label = { Text(L.s("角色 id（逗号分隔，* = 所有角色，留空 = 不分配）", "Fighter ids (comma-separated, * = everyone, empty = unassigned)")) }, singleLine = true)
                for (m in mine) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(m.id in packSelection, { if (it) packSelection.add(m.id) else packSelection.remove(m.id) }); Text(m.name)
                }
            }
        }, confirmButton = {
            TextButton({
                runCatching {
                    container.moves.exportPack(mine.filter { it.id in packSelection }, name, fighters.split(",").map { it.trim() }.filter { it.isNotEmpty() })
                }.onSuccess { f ->
                    packDialog = false
                    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
                }.onFailure { Toast.makeText(ctx, it.message, Toast.LENGTH_LONG).show() }
            }) { Text(L.s("导出", "Export")) }
        }, dismissButton = { TextButton({ packDialog = false }) { Text(L.s("取消", "Cancel")) } })
    }
}
