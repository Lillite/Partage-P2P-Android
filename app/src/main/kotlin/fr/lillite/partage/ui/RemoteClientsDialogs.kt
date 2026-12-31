package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.remote.RemoteModel
import fr.lillite.partage.remote.addMagnet
import fr.lillite.partage.remote.addTorrentFile
import fr.lillite.partage.remote.setPriority
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.remote.RemotePriority
import fr.lillite.partage.search.seedbox.remote.RemoteTorrent
import fr.lillite.partage.search.seedbox.remote.RemoteTrackerState

/** The dialogs of the page that belong to the client as a whole (LE-44: the certificate). */
@Composable
internal fun RemoteDialogs(model: RemoteModel, current: SeedboxConfig?, v: RemoteModel.View) {
    val u = v.untrusted ?: return
    val name = current?.name.orEmpty()
    // a changed certificate may be someone in the middle: « Annuler » comes first, replacing asks a ticked box
    var renewed by remember(u.fingerprint) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = model::dismissCertificate,
        title = { Text(stringResource(if (u.changed) R.string.distants_cert_change_titre else R.string.distants_cert_titre)) },
        text = {
            Column {
                Text(
                    stringResource(if (u.changed) R.string.distants_cert_change_texte else R.string.distants_cert_texte, name, u.fingerprint),
                    Modifier.testTag("distant-certificat"),
                )
                if (u.changed) {
                    Row(Modifier.checkRow(renewed) { renewed = it }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(renewed, null, RowControl)
                        Text(stringResource(R.string.distants_cert_renouvele))
                    }
                }
            }
        },
        confirmButton = {
            if (u.changed) {
                TextButton(model::dismissCertificate) { Text(stringResource(R.string.distants_annuler)) }
            } else {
                TextButton({ model.trust(u.fingerprint) }) { Text(stringResource(R.string.distants_cert_confiance)) }
            }
        },
        dismissButton = {
            if (u.changed) {
                TextButton({ model.trust(u.fingerprint) }, enabled = renewed) { Text(stringResource(R.string.distants_cert_remplacer)) }
            } else {
                TextButton(model::dismissCertificate) { Text(stringResource(R.string.distants_annuler)) }
            }
        },
    )
}

/** LE-39: add a magnet or a .torrent file, paused or not. */
@Composable
internal fun AddDialog(model: RemoteModel, client: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var magnet by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val added = stringResource(R.string.distants_ajoute, client)
    val report: (String?) -> Unit = { e -> message = e ?: added }
    val tooBig = stringResource(R.string.distants_trop_gros)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        // read off the main thread, bounded: a .torrent is small, anything bigger is not one
        model.addTorrentFile(context, uri, paused) { e -> message = if (e == RemoteModel.TOO_BIG) tooBig else e ?: added }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.distants_ajouter_aimant)) },
        text = {
            Column {
                OutlinedTextField(magnet, { magnet = it }, label = { Text(stringResource(R.string.distants_aimant)) }, minLines = 2)
                Row(Modifier.checkRow(paused) { paused = it }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(paused, null, RowControl)
                    Text(stringResource(R.string.distants_ajouter_en_pause))
                }
                TextButton({ pick.launch(arrayOf("application/x-bittorrent", "application/octet-stream")) }) { Text(stringResource(R.string.distants_ajouter_fichier)) }
                message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton({ model.addMagnet(magnet, paused, report) }, enabled = magnet.trim().startsWith("magnet:", ignoreCase = true)) {
                Text(stringResource(R.string.distants_appliquer))
            }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.distants_fermer)) } },
    )
}

/** LE-39: limits in KiB/s (0 = none), for a torrent or the whole client. Values are bytes/s. */
@Composable
internal fun LimitsDialog(title: String, down: Long, up: Long, onClose: () -> Unit, apply: (Long, Long) -> Unit) {
    var d by remember { mutableStateOf((down / KIB).toString()) }
    var u by remember { mutableStateOf((up / KIB).toString()) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(d, { d = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.distants_limite_rec)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                OutlinedTextField(u, { u = it.filter(Char::isDigit) }, label = { Text(stringResource(R.string.distants_limite_env)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
        },
        confirmButton = {
            TextButton({
                apply((d.toLongOrNull() ?: 0) * KIB, (u.toLongOrNull() ?: 0) * KIB)
                onClose()
            }) { Text(stringResource(R.string.distants_appliquer)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.distants_annuler)) } },
    )
}

private const val KIB = 1024L

/** LE-39: remove, with or without the files on the remote device. */
@Composable
internal fun RemoveDialog(model: RemoteModel, t: RemoteTorrent, onClose: () -> Unit) {
    var files by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.distants_supprimer_titre, t.name)) },
        text = {
            Row(Modifier.checkRow(files) { files = it }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(files, null, RowControl)
                Text(stringResource(R.string.distants_supprimer_fichiers))
            }
        },
        confirmButton = {
            TextButton({
                model.act { remove(listOf(t.hash), files) }
                onClose()
            }) { Text(stringResource(R.string.distants_supprimer)) }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.distants_annuler)) } },
    )
}

/** LE-40: files with their priority, trackers, peers. */
@Composable
internal fun DetailDialog(model: RemoteModel, t: RemoteTorrent, onClose: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<Result<RemoteModel.Detail>?>(null) }
    var round by remember { mutableIntStateOf(0) }
    LaunchedEffect(t.hash, round) { model.detail(t.hash) { detail = it } }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t.name, maxLines = 2) },
        text = {
            Column {
                PrimaryTabRow(tab) {
                    listOf(R.string.distants_fichiers, R.string.distants_trackers, R.string.distants_pairs).forEachIndexed { i, label ->
                        Tab(tab == i, { tab = i }, text = { Text(stringResource(label)) })
                    }
                }
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp).testTag("distant-detail")) {
                    val d = detail
                    when {
                        d == null -> Text(stringResource(R.string.distants_connexion))
                        d.isFailure -> Text(stringResource(R.string.distants_erreur, d.exceptionOrNull()?.message.orEmpty()))
                        else -> DetailTab(model, t, d.getOrThrow(), tab) { round++ }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClose) { Text(stringResource(R.string.distants_fermer)) } },
    )
}

@Composable
private fun DetailTab(model: RemoteModel, t: RemoteTorrent, d: RemoteModel.Detail, tab: Int, again: () -> Unit) {
    val empty = stringResource(R.string.distants_vide)
    val priorities = model.view.collectAsState().value.priorities
    var error by remember { mutableStateOf<String?>(null) }
    val failed: (String?) -> Unit = { e ->
        error = e
        again()
    }
    error?.let { Text(stringResource(R.string.distants_erreur, it), color = MaterialTheme.colorScheme.error) }
    when (tab) {
        0 -> if (d.files.isEmpty()) Text(empty) else d.files.forEach { f ->
            Text(f.name, style = MaterialTheme.typography.bodyMedium)
            Text("${(f.progress * 100).toInt()} % · ${Format.size(f.size)}", style = MaterialTheme.typography.bodySmall)
            Row {
                listOf(
                    RemotePriority.SKIP to R.string.distants_prio_ignorer, RemotePriority.LOW to R.string.distants_prio_basse,
                    RemotePriority.NORMAL to R.string.distants_prio_normale, RemotePriority.HIGH to R.string.distants_prio_haute,
                ).filter { it.first in priorities }.forEach { (p, label) ->
                    FilterChip(f.priority == p, { model.setPriority(t.hash, f.index, p) { e -> failed(e) } }, { Text(stringResource(label)) }, Modifier.padding(end = 4.dp))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
        }

        1 -> if (d.trackers.isEmpty()) Text(empty) else d.trackers.forEach { tr ->
            Text(tr.url, style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.distants_tracker_ligne, trackerLabel(tr.status), tr.peers, tr.seeds) + if (tr.message.isNotEmpty()) " · ${tr.message}" else "", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
        }

        else -> if (d.peers.isEmpty()) Text(empty) else d.peers.forEach { p ->
            Text("${p.address} · ${p.client}", style = MaterialTheme.typography.bodyMedium)
            Text("${(p.progress * 100).toInt()} % · ↓ ${Format.rate(p.down)} · ↑ ${Format.rate(p.up)} · ${p.flags}", style = MaterialTheme.typography.bodySmall)
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
        }
    }
}

@Composable
private fun trackerLabel(s: RemoteTrackerState): String = stringResource(
    when (s) {
        RemoteTrackerState.DISABLED -> R.string.distants_tracker_desactive
        RemoteTrackerState.NOT_CONTACTED -> R.string.distants_tracker_attente
        RemoteTrackerState.WORKING -> R.string.distants_tracker_marche
        RemoteTrackerState.UPDATING -> R.string.distants_tracker_maj
        RemoteTrackerState.NOT_WORKING -> R.string.distants_tracker_panne
        RemoteTrackerState.UNKNOWN -> R.string.distants_tracker_inconnu
    },
)
