package fr.lillite.partage.player

import androidx.compose.runtime.Composable

/** LG-8, LG-9 outside the player: what to show for a file, without playing it. */
data class MediaTool(val item: PlayItem, val sheet: Boolean)

/** The media sheet or the contact sheet of a file of « Mes fichiers » or of a torrent. */
@Composable
fun MediaToolDialog(tool: MediaTool?, close: () -> Unit) {
    val t = tool ?: return
    if (t.sheet) SheetDialog(t.item, null, close) else InfoDialog(t.item, null, close)
}
