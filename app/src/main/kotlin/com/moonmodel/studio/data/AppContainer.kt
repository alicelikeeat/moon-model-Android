package com.moonmodel.studio.data

import android.content.Context
import com.moonmodel.studio.core.moves.MAMove
import com.moonmodel.studio.core.moves.MoveLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class AppContainer(context: Context) {
    val library = LibraryRepository(context)
    val settings = SettingsStore(context)
    val moves = MoveStore(context)
}

/** 我的招式：filesDir/Moves/<id>.moonmove（与 iOS Documents/Moves 相同的单文件格式）。 */
class MoveStore(context: Context) {
    val directory = File(context.filesDir, "Moves").also { it.mkdirs() }
    private val exportDir = File(context.cacheDir, "exports").also { it.mkdirs() }
    private val _moves = MutableStateFlow(load())
    val moves: StateFlow<List<MAMove>> = _moves

    private fun load(): List<MAMove> = (directory.listFiles() ?: emptyArray())
        .filter { it.extension == "moonmove" }
        .mapNotNull { f -> runCatching { MoveLibrary.parse(f.readBytes()).firstOrNull() }.getOrNull() }
        .sortedBy { it.name }

    fun file(id: String) = File(directory, "$id.moonmove")

    fun save(move: MAMove) {
        file(move.id).writeBytes(move.jsonBytes())
        _moves.value = load()
    }

    fun delete(id: String) {
        file(id).delete()
        _moves.value = load()
    }

    /** 导入 .moonmove / .moonmoves（无效文件整体拒绝，说明原因）。 */
    fun import(data: ByteArray): List<MAMove> {
        val moves = MoveLibrary.parse(data)
        moves.forEach { file(it.id).writeBytes(it.jsonBytes()) }
        _moves.value = load()
        return moves
    }

    fun exportMove(move: MAMove): File = File(exportDir, "${move.id}.moonmove").also { it.writeBytes(move.jsonBytes()) }

    fun exportPack(moves: List<MAMove>, name: String, fighters: List<String>): File =
        File(exportDir, MoveLibrary.packFileName(name)).also { it.writeText(MoveLibrary.packJson(moves, name, fighters)) }
}
