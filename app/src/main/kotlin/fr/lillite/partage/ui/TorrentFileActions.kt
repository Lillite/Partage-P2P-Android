package fr.lillite.partage.ui

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TorrentFilesModel
import fr.lillite.partage.TorrentFilesModel.Goal
import fr.lillite.partage.i18n.appText

/**
 * The extra actions on a torrent, in addition to downloading it in the app: save the .torrent on
 * the device, share it (to someone, to a seedbox app…), copy the magnet, send it to one's own seedbox.
 * [act] runs one of them; the screens give it the link, the bytes or the transfer they show.
 */
@Composable
fun TorrentFileChips(act: (Goal) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip(appText(R.string.bt_torrentfileactions_enregistrer_torrent), Icons.Default.Save, enabled) { act(Goal.SAVE) }
        Chip(appText(R.string.bt_torrentfileactions_partager_torrent), Icons.Default.Share, enabled) { act(Goal.SHARE) }
        Chip(appText(R.string.bt_torrentfileactions_copier_magnet), Icons.Default.ContentCopy, enabled) { act(Goal.MAGNET) }
        Chip(appText(R.string.bt_seedboxui_envoyer_seedbox), Icons.Default.CloudUpload, enabled) { act(Goal.SEEDBOX) }
    }
}

@Composable
private fun Chip(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
        leadingIcon = { Icon(icon, null, Modifier.size(AssistChipDefaults.IconSize)) },
    )
}

/** The actions for a link found on a screen (search result, feed item…). */
@Composable
fun TorrentLinkChips(link: String, label: String?, modifier: Modifier = Modifier) {
    val files: TorrentFilesModel = viewModel()
    TorrentFileChips({ files.fromLink(link, label, it) }, modifier)
}

/** True when [link] leads to a torrent (magnet, .torrent address, or a result's page on a site). */
fun isTorrentLink(link: String): Boolean {
    val l = link.trim()
    return l.startsWith("magnet:?", true) && fr.lillite.partage.core.Links.parseMagnet(l) != null ||
        l.startsWith("http://", true) || l.startsWith("https://", true)
}

/**
 * Shown once in the root: the progress while a magnet's file is asked to peers, the warning for a
 * private torrent, the « Enregistrer sous » picker and the share sheet.
 */
@Composable
fun TorrentFilesHost(vm: MainViewModel) {
    val files: TorrentFilesModel = viewModel()
    val step by files.step.collectAsState()
    val message by files.message.collectAsState()
    val ctx = LocalContext.current
    // A toast, not the main snackbar: the add screen and a torrent's page are full-screen windows above it.
    LaunchedEffect(message) {
        message?.let { android.widget.Toast.makeText(ctx, it, android.widget.Toast.LENGTH_LONG).show(); files.messageShown() }
    }
    val verify by files.verify.collectAsState()
    LaunchedEffect(verify) { verify?.let { vm.openVerification(it); files.verifyShown() } }
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(TorrentFilesModel.MIME)) { files.write(it) }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { files.writeMany(it) }

    when (val s = step) {
        null -> Unit
        is TorrentFilesModel.Step.Fetching -> AlertDialog(
            onDismissRequest = {},
            title = { Text(if (s.sending) appText(R.string.bt_torrentfileactions_envoi_seedbox) else appText(R.string.bt_torrentfileactions_preparation_fichier_torrent)) },
            text = {
                Column {
                    Text(s.label, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (s.sending) appText(R.string.bt_torrentfileactions_connexion_seedbox_envoi)
                        else if (s.fromPeers) appText(R.string.bt_torrentfileactions_lien_magnet_contient)
                        else appText(R.string.bt_torrentfileactions_recuperation_fichier),
                        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                    )
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(files::cancel) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
        is TorrentFilesModel.Step.Warn -> AlertDialog(
            onDismissRequest = files::cancel,
            title = { Text(appText(R.string.bt_torrentfileactions_torrent_prive)) },
            text = {
                Text(
                    (if (s.label.isNotBlank()) s.label + "\n\n" else "") +
                        appText(R.string.bt_torrentfileactions_torrent_vient_tracker),
                )
            },
            confirmButton = {
                TextButton(files::confirmWarning) {
                    Text(if (s.goal == Goal.MAGNET) appText(R.string.bt_torrentfileactions_copier_quand_meme) else appText(R.string.bt_torrentfileactions_partager_quand_meme))
                }
            },
            dismissButton = { TextButton(files::cancel) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
        is TorrentFilesModel.Step.Save -> LaunchedEffect(s) {
            files.pickerOpened()
            runCatching { saveAs.launch(s.ready.info.fileName) }.onFailure { files.write(null) }
        }
        is TorrentFilesModel.Step.Seedbox -> SeedboxSendDialog(files, s)
        is TorrentFilesModel.Step.SaveMany -> LaunchedEffect(s) {
            files.pickerOpened()
            runCatching { folder.launch(null) }.onFailure { files.writeMany(null) }
        }
        is TorrentFilesModel.Step.Share -> LaunchedEffect(s) {
            runCatching {
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fichiers", s.file)
                val send = Intent(Intent.ACTION_SEND)
                    .setType(TorrentFilesModel.MIME)
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_TITLE, s.info.fileName)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(s.info.fileName, uri)
                ctx.startActivity(Intent.createChooser(send, appText(R.string.bt_torrentfileactions_partager_fichier_torrent)))
            }.onFailure { android.widget.Toast.makeText(ctx, appText(R.string.bt_torrentfileactions_partage_impossible) + (it.message ?: appText(R.string.bt_torrentfileactions_erreur)), android.widget.Toast.LENGTH_LONG).show() }
            files.shared()
        }
    }
}
