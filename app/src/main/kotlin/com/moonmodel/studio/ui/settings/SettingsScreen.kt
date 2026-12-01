package com.moonmodel.studio.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.moonmodel.studio.BuildConfig
import com.moonmodel.studio.core.ai.ClaudeService
import com.moonmodel.studio.core.scene.TargetProfile
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.ui.GlassCard
import com.moonmodel.studio.ui.L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer) {
    val s = container.settings
    val hasKey by s.hasKey.collectAsState()
    val model by s.model.collectAsState()
    val profile by s.profile.collectAsState()
    var key by remember { mutableStateOf("") }
    Scaffold(topBar = { LargeTopAppBar(title = { Text(L.s("设置", "Settings")) }) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("Claude", style = MaterialTheme.typography.titleMedium)
                Text(L.s("AI 优化会把模型体检报告（只有统计数据，不上传模型文件）发给 Claude。API Key 用 Android Keystore 加密保存在本机。",
                    "AI optimize sends the model report (statistics only, never the model file) to Claude. Your API key is encrypted with the Android Keystore and stays on this device."),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    label = { Text(if (hasKey) L.s("已保存 API Key（输入新值替换）", "API key saved (type to replace)") else "Anthropic API Key") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = key.isNotBlank(), onClick = { s.setApiKey(key); key = "" }) { Text(L.s("保存", "Save")) }
                    OutlinedButton(enabled = hasKey, onClick = { s.setApiKey("") }) { Text(L.s("删除", "Remove")) }
                }
                Text(L.s("模型", "Model"), style = MaterialTheme.typography.labelLarge)
                for ((id, title) in ClaudeService.models) {
                    Row(verticalAlignment = Alignment.CenterVertically) { RadioButton(model == id, { s.setModel(id) }); Text(title) }
                }
            }
            GlassCard(Modifier.fillMaxWidth()) {
                Text(L.s("默认目标平台", "Default target"), style = MaterialTheme.typography.titleMedium)
                for (p in TargetProfile.entries) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(profile == p, { s.setProfile(p) })
                        Text(L.s(p.title, p.titleEn) + "  · %,d △ · ${p.textureMax}px".format(p.triangleBudget))
                    }
                }
            }
            GlassCard(Modifier.fillMaxWidth()) {
                Text(L.s("关于", "About"), style = MaterialTheme.typography.titleMedium)
                Text("Moon Studio for Android ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                Text(L.s("招式文件与 iOS 版 Moon Studio、Moon Action 完全兼容（moonaction.move / moonaction.moves v1）。",
                    "Move files are fully compatible with Moon Studio for iOS and Moon Action (moonaction.move / moonaction.moves v1)."), style = MaterialTheme.typography.bodySmall)
                Text("Filament · gltfio · ufbx · Draco · meshoptimizer · MediaPipe · Anthropic Java SDK", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
