package com.moonmodel.studio.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SportsMartialArts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.data.AppContainer
import com.moonmodel.studio.ui.library.LibraryScreen
import com.moonmodel.studio.ui.moves.MoveEditorScreen
import com.moonmodel.studio.ui.moves.MovesScreen
import com.moonmodel.studio.ui.settings.SettingsScreen
import com.moonmodel.studio.ui.video.VideoImitationScreen
import com.moonmodel.studio.ui.viewer.ModelDetailScreen

sealed interface Screen {
    data class Model(val id: String) : Screen
    data class MoveEditor(val move: MAMove) : Screen
    data object Video : Screen
}

/** 简单的导航：底部三个页签 + 详情页栈。 */
class Navigator {
    val stack = mutableStateListOf<Screen>()
    fun push(s: Screen) { stack.add(s) }
    fun pop() { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) }
    fun replaceTop(s: Screen) { pop(); push(s) }
}

@Composable
fun AppRoot(container: AppContainer, nav: Navigator) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val top = nav.stack.lastOrNull()
    BackHandler(enabled = top != null) { nav.pop() }
    when (top) {
        is Screen.Model -> ModelDetailScreen(container, top.id, onBack = { nav.pop() })
        is Screen.MoveEditor -> MoveEditorScreen(container, top.move, onBack = { nav.pop() })
        Screen.Video -> VideoImitationScreen(onBack = { nav.pop() }, onCreated = { nav.replaceTop(Screen.MoveEditor(it)) })
        null -> Scaffold(bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Filled.ViewInAr, null) }, label = { Text(L.s("模型库", "Library")) })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Filled.SportsMartialArts, null) }, label = { Text(L.s("招式", "Moves")) })
                NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Filled.Settings, null) }, label = { Text(L.s("设置", "Settings")) })
            }
        }) { pad ->
            androidx.compose.foundation.layout.Box(Modifier.padding(pad)) {
                when (tab) {
                    0 -> LibraryScreen(container) { nav.push(Screen.Model(it.id)) }
                    1 -> MovesScreen(container, onEdit = { nav.push(Screen.MoveEditor(it)) }, onVideo = { nav.push(Screen.Video) })
                    else -> SettingsScreen(container)
                }
            }
        }
    }
    @Suppress("UNUSED_VARIABLE") val unused = remember { 0 }
}
