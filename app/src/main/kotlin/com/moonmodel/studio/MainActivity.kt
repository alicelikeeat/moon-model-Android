package com.moonmodel.studio

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.moonmodel.studio.ui.AppRoot
import com.moonmodel.studio.ui.L
import com.moonmodel.studio.ui.MoonTheme
import com.moonmodel.studio.ui.Navigator
import com.moonmodel.studio.ui.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val nav = Navigator()
    private val container get() = (application as MoonStudioApp).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MoonTheme { AppRoot(container, nav) } }
        if (savedInstanceState == null) handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** 「用 Moon Studio 打开」：.moonmove / .moonmoves 进招式页，其他按模型导入。 */
    private fun handle(intent: Intent?) {
        val uri: Uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        } ?: return
        lifecycleScope.launch {
            val head = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openInputStream(uri)?.use { s -> ByteArray(256).let { b -> val n = s.read(b); if (n > 0) b.copyOf(n) else ByteArray(0) } } }.getOrNull()
            } ?: ByteArray(0)
            val text = String(head, Charsets.UTF_8)
            if (text.contains("moonaction.move")) {
                runCatching { withContext(Dispatchers.IO) { container.moves.import(contentResolver.openInputStream(uri)!!.use { it.readBytes() }) } }
                    .onSuccess { moves ->
                        Toast.makeText(this@MainActivity, L.s("导入了 ${moves.size} 个招式", "Imported ${moves.size} moves"), Toast.LENGTH_SHORT).show()
                        moves.firstOrNull()?.let { nav.push(Screen.MoveEditor(it)) }
                    }
                    .onFailure { Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
                return@launch
            }
            runCatching { container.library.import(listOf(uri)) }
                .onSuccess { records -> records.firstOrNull()?.let { nav.push(Screen.Model(it.id)) } }
                .onFailure { Toast.makeText(this@MainActivity, it.message, Toast.LENGTH_LONG).show() }
        }
    }
}
