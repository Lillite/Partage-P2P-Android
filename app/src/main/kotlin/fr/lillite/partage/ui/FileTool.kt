package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtDetail
import fr.lillite.partage.bittorrent.BtFileTree
import fr.lillite.partage.bittorrent.ChecksumFiles
import fr.lillite.partage.bittorrent.PartSuffix
import fr.lillite.partage.bittorrent.PartialZip
import fr.lillite.partage.core.Format
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/* Lot 3a in the Files tab: .nfo text (LC-16), partial archive (LC-17), move one file and relocate (LC-15), file order (LC-19). */

/** What the Files tab opens over itself. */
internal sealed interface FileTool {
    data class Text(val file: File) : FileTool
    data class Zip(val file: File, val size: Long) : FileTool
    data class Move(val index: Int, val name: String) : FileTool
    data object Order : FileTool
    data object Relocate : FileTool
}

/** The lot 3a lines of a file's menu. */
@Composable
internal fun FileToolItems(savePath: String, file: BtFileTree.Leaf, close: () -> Unit, open: (FileTool) -> Unit) {
    val path = File(savePath, file.path)
    val ext = PartSuffix.remove(file.path).substringAfterLast('.', "").lowercase()
    if (file.done >= file.size && ext in setOf("nfo", "txt", "sfv", "md5", "diz")) {
        DropdownMenuItem({ Text(appText(R.string.ux_filetool_voir_texte)) }, { open(FileTool.Text(path)); close() })
    }
    if (ext == "zip" && file.done > 0) DropdownMenuItem({ Text(appText(R.string.ux_filetool_contenu_archive)) }, { open(FileTool.Zip(path, file.size)); close() })
    DropdownMenuItem({ Text(appText(R.string.ux_filetool_deplacer_fichier)) }, { open(FileTool.Move(file.index, path.name)); close() })
}

/** The dialog of [tool]. */
@Composable
internal fun FileToolDialog(vm: MainViewModel, id: String, d: BtDetail, savePath: String, tool: FileTool, close: () -> Unit) {
    when (tool) {
        is FileTool.Text -> TextFileDialog(tool.file, close)

        is FileTool.Zip -> ZipDialog(tool, close)

        is FileTool.Move -> FolderBrowserDialog(vm = vm, title = appText(R.string.ux_filetool_deplacer, tool.name), start = savePath, close = close, pick = { dir ->
            vm.background { vm.copyMessage(if (vm.bt.moveFile(id, tool.index, dir.absolutePath)) appText(R.string.ux_filetool_deplacement_demande_journal) else appText(R.string.ux_filetool_deplacement_impossible)) }
            close()
        })

        FileTool.Relocate -> FolderBrowserDialog(vm = vm, title = appText(R.string.ux_filetool_dossier_sont_deja), start = savePath, close = close, pick = { dir ->
            vm.background { vm.bt.relocate(id, dir.absolutePath); vm.copyMessage(appText(R.string.ux_filetool_verification_donnees, dir.name)) }
            close()
        })

        FileTool.Order -> OrderDialog(vm, id, d, close)
    }
}

/** LC-16: a .nfo (UTF-8, else the DOS code page of its ASCII art), .txt, .sfv or .md5, in a fixed-width font. */
@Composable
private fun TextFileDialog(file: File, close: () -> Unit) {
    val text by produceState<String?>(null, file) {
        value = withContext(Dispatchers.IO) { runCatching { ChecksumFiles.nfoText(head(file, 512 * 1024)) }.getOrElse { appText(R.string.ux_filetool_lecture_impossible, it.message) } }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            SelectionContainer {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    Text(text ?: appText(R.string.ux_filetool_lecture), fontFamily = FontFamily.Monospace)
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ux_filetool_fermer)) } },
    )
}

/** LC-17: the list of a .zip still downloading, read from its end (the last piece must be there). */
@Composable
private fun ZipDialog(tool: FileTool.Zip, close: () -> Unit) {
    val entries by produceState<List<PartialZip.Entry>?>(null, tool) {
        value = withContext(Dispatchers.IO) { runCatching { PartialZip.list(PartialZip.tailOf(tool.file), tool.size) }.getOrNull() } ?: emptyList()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ux_filetool_contenu, tool.file.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            val list = entries
            when {
                list == null -> Text(appText(R.string.ux_filetool_lecture))

                list.isEmpty() -> Text(appText(R.string.ux_filetool_liste_illisible_instant))

                else -> LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    itemsIndexed(list, key = { i, _ -> i }) { _, e -> Text("${e.name} · ${Format.size(e.size)}") }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.ux_filetool_fermer)) } },
    )
}

/** LC-19: files one after the other: the first gets the highest priority, and so on down. */
@Composable
private fun OrderDialog(vm: MainViewModel, id: String, d: BtDetail, close: () -> Unit) {
    // built once: the detail is read again every second while downloading
    val order = remember(id) { mutableStateListOf<Int>().apply { addAll(d.files.filter { it.priority.value > 0 }.map { it.index }) } }
    val names = remember(id) { d.files.associate { it.index to it.path.substringAfterLast('/') } }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.ux_filetool_ordre_telechargement)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 480.dp)) {
                itemsIndexed(order, key = { _, i -> i }) { pos, i ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${pos + 1}. ${names[i]}", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IconButton({ if (pos > 0) { order.removeAt(pos); order.add(pos - 1, i) } }, enabled = pos > 0) { Icon(Icons.Default.KeyboardArrowUp, appText(R.string.ux_filetool_monter, names[i])) }
                        IconButton({ if (pos < order.size - 1) { order.removeAt(pos); order.add(pos + 1, i) } }, enabled = pos < order.size - 1) { Icon(Icons.Default.KeyboardArrowDown, appText(R.string.ux_filetool_descendre, names[i])) }
                    }
                }
            }
        },
        confirmButton = { TextButton({ val o = order.toList(); vm.background { vm.bt.setFileOrder(id, o) }; close() }) { Text(appText(R.string.ux_filetool_appliquer)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.ux_emuleschedule_annuler)) } },
    )
}

/** The first [max] bytes of [file] (Android 9 has no InputStream.readNBytes). */
private fun head(file: File, max: Int): ByteArray = java.io.RandomAccessFile(file, "r").use { r ->
    val b = ByteArray(minOf(r.length(), max.toLong()).toInt())
    r.readFully(b)
    b
}
