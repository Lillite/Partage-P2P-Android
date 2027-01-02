@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.mutable.MutableFolder
import fr.lillite.partage.bittorrent.mutable.MutableFolders
import fr.lillite.partage.bittorrent.mutable.MutableLink
import fr.lillite.partage.bittorrent.mutable.MutablePublication
import fr.lillite.partage.bittorrent.mutable.MutableSubscription
import fr.lillite.partage.bittorrent.mutable.MutableTorrents
import fr.lillite.partage.bittorrent.mutable.MutableUpdate
import fr.lillite.partage.core.Format
import fr.lillite.partage.mutable.MutableKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * LF-10, LF-11: BitTorrent › Outils › Torrents mutables. The BEP 46 links followed (what each one
 * points to, what is done with a new version, read again now, stop following) and the links this
 * phone publishes (publish a torrent, point a link at a new version, copy, share, QR, stop).
 */
@Composable
internal fun MutableTorrentsScreen(vm: MainViewModel) {
    val bt = vm.bt
    val subs by bt.mutables.subscriptions.collectAsState()
    val pubs by bt.publications.list.collectAsState()
    val torrents by bt.torrents.collectAsState()
    val folders by bt.folders.list.collectAsState()
    val context = LocalContext.current
    val res = LocalResources.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<MutablePublication?>(null) }
    var publishing by rememberSaveable { mutableStateOf(false) }
    var qr by remember { mutableStateOf<String?>(null) }
    var keyLost by remember { mutableStateOf(false) }
    val app = context.applicationContext
    androidx.compose.runtime.LaunchedEffect(Unit) { keyLost = withContext(Dispatchers.IO) { MutableKey.unreadable(app) } }

    fun write(action: suspend () -> Unit) {
        scope.launch {
            val failed = runCatching { withContext(Dispatchers.IO) { action() } }.exceptionOrNull()
            if (failed != null) message = failed.message ?: failed.javaClass.simpleName
        }
    }

    fun run(action: suspend () -> String?) {
        if (busy) return
        busy = true
        scope.launch {
            message = runCatching { withContext(Dispatchers.IO) { action() } }.getOrElse { it.message ?: it.javaClass.simpleName }
            busy = false
        }
    }

    // LF-12: a folder chosen with the system picker, never typed
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.resolvePath(uri) { path ->
                if (path == null) message = res.getString(R.string.lf_mutable_dossier_sans_chemin)
                else run {
                    val (link, problem) = bt.shareFolder(java.io.File(path), "")
                    copy(context, link.toMagnet())
                    if (problem.isEmpty()) res.getString(R.string.lf_mutable_publie_ok) else res.getString(R.string.lf_mutable_publie_attente, problem)
                }
            }
        }
    }

    LazyColumn(Modifier.fillMaxWidth().testTag("torrents-mutables"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.lf_mutable_intro), style = MaterialTheme.typography.bodyMedium)
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("mutable-message")) }
                if (keyLost) {
                    KeyLostCard {
                        run {
                            // the old links can no longer be updated: they leave the list with the key
                            bt.publications.list.value.forEach { bt.publications.remove(it.saltHex) }
                            MutableKey.forget(app)
                            withContext(Dispatchers.Main) { keyLost = false }
                            null
                        }
                    }
                }
            }
        }
        item { FollowField(busy) { text -> run { follow(vm, text, context) } } }
        item { SectionHeader(stringResource(R.string.lf_mutable_suivis)) }
        if (subs.isEmpty()) item { Hint(stringResource(R.string.lf_mutable_aucun_suivi)) }
        itemsByKey(subs, key = { "s" + it.key }) { s ->
            SubscriptionCard(
                s, torrents, busy, onPolicy = { p -> write { bt.mutables.setPolicy(s.key, p) } },
                onCheck = {
                    run {
                        bt.mutables.check(s.key)
                        null
                    }
                },
                onApply = { how ->
                    run {
                        bt.mutables.applyPending(s.key, how)
                        null
                    }
                },
                onStop = { write { bt.mutables.unsubscribe(s.key) } },
            )
        }
        item { SectionHeader(stringResource(R.string.lf_mutable_publies)) }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Hint(stringResource(R.string.lf_mutable_publies_aide))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { publishing = true }, enabled = !busy && !keyLost, modifier = Modifier.testTag("mutable-publier")) {
                        Text(stringResource(R.string.lf_mutable_publier))
                    }
                    OutlinedButton(onClick = { pickFolder.launch(null) }, enabled = !busy && !keyLost, modifier = Modifier.testTag("mutable-dossier")) {
                        Text(stringResource(R.string.lf_mutable_partager_dossier))
                    }
                }
                Hint(stringResource(R.string.lf_mutable_dossier_aide))
            }
        }
        items(pubs, key = { "p" + it.saltHex }) { p ->
            val folder = folders.firstOrNull { it.saltHex == p.saltHex }
            PublicationCard(
                p, folder, torrents, link = { bt.publicationLink(p) }, busy = busy, onCopy = { copy(context, it) }, onShare = { share(context, it) }, onQr = { qr = it },
                onRepoint = { picking = p },
                onStop = {
                    write {
                        bt.folders.remove(p.saltHex)
                        bt.publications.remove(p.saltHex)
                    }
                },
            )
        }
    }

    if (publishing || picking != null) {
        val editing = picking
        PublishDialog(torrents.filter { !it.isPrivate && it.totalSize > 0 }, editing, onDismiss = {
            publishing = false
            picking = null
        }) { id, name ->
            publishing = false
            picking = null
            run {
                val (link, problem) = bt.publish(id, name, editing?.saltHex)
                copy(context, link.toMagnet())
                if (problem.isEmpty()) res.getString(R.string.lf_mutable_publie_ok) else res.getString(R.string.lf_mutable_publie_attente, problem)
            }
        }
    }
    qr?.let { text ->
        AlertDialog(
            onDismissRequest = { qr = null },
            confirmButton = { TextButton(onClick = { qr = null }) { Text(stringResource(R.string.lf_mutable_fermer)) } },
            text = { QrCode(text, Modifier.size(260.dp).testTag("mutable-qr")) },
        )
    }
}

private suspend fun follow(vm: MainViewModel, text: String, context: Context): String {
    val link = MutableLink.parse(text) ?: return context.getString(R.string.lf_mutable_pas_un_lien)
    val sub = vm.bt.mutables.subscribe(link)
    return if (sub.torrentId.isEmpty()) context.getString(R.string.lf_mutable_attente) else context.getString(R.string.lf_mutable_suivi_ok)
}

private fun copy(context: Context, text: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("magnet", text))
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

@Composable
private fun SectionHeader(text: String) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        HorizontalDivider()
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun KeyLostCard(onForget: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.lf_mutable_cle_perdue))
            TextButton(onClick = onForget, modifier = Modifier.testTag("mutable-nouvelle-cle")) { Text(stringResource(R.string.lf_mutable_nouvelle_cle)) }
        }
    }
}

@Composable
private fun FollowField(busy: Boolean, onFollow: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().testTag("mutable-lien"), singleLine = true,
            label = { Text(stringResource(R.string.lf_mutable_lien)) },
        )
        OutlinedButton(onClick = { onFollow(text.trim()) }, enabled = !busy && text.isNotBlank(), modifier = Modifier.testTag("mutable-suivre")) {
            Text(stringResource(R.string.lf_mutable_suivre))
        }
    }
}

@Composable
private fun SubscriptionCard(
    s: MutableSubscription,
    torrents: List<BtTorrent>,
    busy: Boolean,
    onPolicy: (MutableUpdate) -> Unit,
    onCheck: () -> Unit,
    onApply: (MutableUpdate) -> Unit,
    onStop: () -> Unit,
) {
    val shown = torrents.firstOrNull { it.id == s.torrentId }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("mutable-suivi")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(s.name.ifBlank { shown?.name ?: s.key.take(16) }, style = MaterialTheme.typography.titleSmall)
            Text(
                when {
                    shown != null -> stringResource(R.string.lf_mutable_pointe, shown.name, s.seq)
                    s.torrentId.isEmpty() -> stringResource(R.string.lf_mutable_attente)
                    else -> stringResource(R.string.lf_mutable_hors_liste)
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (s.problem.isNotEmpty()) {
                val why = when (s.problem) {
                    MutableTorrents.NOTHING -> stringResource(R.string.lf_mutable_rien_lu)
                    MutableTorrents.REMOVED -> stringResource(R.string.lf_mutable_retire)
                    else -> s.problem
                }
                Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            // LF-27: the link kept alive from here
            if (s.keptAt > 0) {
                val ago = Format.eta(((System.currentTimeMillis() - s.keptAt) / 1000).coerceAtLeast(0))
                Text(pluralStringResource(R.plurals.lf_mutable_entretenu, s.keptBy, ago, s.keptBy), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("mutable-entretenu"))
            }
            Text(stringResource(R.string.lf_mutable_nouvelle_version), style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((p, label) in listOf(
                    MutableUpdate.REPLACE to R.string.lf_mutable_remplacer,
                    MutableUpdate.KEEP_OLD to R.string.lf_mutable_garder,
                    MutableUpdate.ASK to R.string.lf_mutable_demander,
                )) {
                    FilterChip(s.policy == p, onClick = { onPolicy(p) }, label = { Text(stringResource(label)) })
                }
            }
            if (s.pending.isNotEmpty()) {
                Text(stringResource(R.string.lf_mutable_version_attend, s.pendingSeq), color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onApply(MutableUpdate.REPLACE) }, enabled = !busy) { Text(stringResource(R.string.lf_mutable_remplacer)) }
                    OutlinedButton(onClick = { onApply(MutableUpdate.KEEP_OLD) }, enabled = !busy) { Text(stringResource(R.string.lf_mutable_garder)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onCheck, enabled = !busy) { Text(stringResource(R.string.lf_mutable_relire)) }
                TextButton(onClick = onStop) { Text(stringResource(R.string.lf_mutable_ne_plus_suivre)) }
            }
        }
    }
}

@Composable
private fun PublicationCard(
    p: MutablePublication,
    folder: MutableFolder?,
    torrents: List<BtTorrent>,
    link: () -> MutableLink?,
    busy: Boolean,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onQr: (String) -> Unit,
    onRepoint: () -> Unit,
    onStop: () -> Unit,
) {
    // the key is opened off the main thread (keystore, disk)
    val magnet by produceState<String?>(null, p) { value = withContext(Dispatchers.IO) { runCatching { link() }.getOrNull()?.toMagnet() } }
    val torrent = torrents.firstOrNull { it.id == p.torrentId }
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("mutable-publication")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(p.name.ifBlank { torrent?.name.orEmpty() }, style = MaterialTheme.typography.titleSmall)
            Text(
                if (torrent != null) stringResource(R.string.lf_mutable_pointe_vers, torrent.name) else stringResource(R.string.lf_mutable_hors_liste),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                if (p.publishedAt > 0) stringResource(R.string.lf_mutable_publie_le, android.text.format.DateUtils.getRelativeTimeSpanString(p.publishedAt).toString()) else stringResource(R.string.lf_mutable_pas_encore),
                style = MaterialTheme.typography.bodySmall,
            )
            if (p.problem.isNotEmpty()) Text(p.problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            folder?.let { f ->
                Text(stringResource(R.string.lf_mutable_dossier_suivi, f.path), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("mutable-dossier-suivi"))
                val why = when (f.problem) {
                    "" -> null
                    MutableFolders.GONE -> stringResource(R.string.lf_mutable_dossier_absent)
                    MutableFolders.EMPTY -> stringResource(R.string.lf_mutable_dossier_vide)
                    MutableFolders.TOO_MANY -> stringResource(R.string.lf_mutable_dossier_trop)
                    else -> f.problem
                }
                why?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) {
                magnet?.let { m ->
                    TextButton(onClick = { onCopy(m) }) { Text(stringResource(R.string.lf_mutable_copier)) }
                    TextButton(onClick = { onShare(m) }) { Text(stringResource(R.string.lf_mutable_partager)) }
                    TextButton(onClick = { onQr(m) }) { Text(stringResource(R.string.lf_mutable_qr)) }
                }
                // a shared folder makes its versions by itself
                if (folder == null) TextButton(onClick = onRepoint, enabled = !busy, modifier = Modifier.testTag("mutable-changer")) { Text(stringResource(R.string.lf_mutable_changer)) }
                TextButton(onClick = onStop) { Text(stringResource(R.string.lf_mutable_arreter)) }
            }
        }
    }
}

@Composable
private fun PublishDialog(torrents: List<BtTorrent>, editing: MutablePublication?, onDismiss: () -> Unit, onPublish: (String, String) -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(editing?.torrentId.orEmpty()) }
    var name by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (editing == null) R.string.lf_mutable_publier else R.string.lf_mutable_changer)) },
        text = {
            LazyColumn(Modifier.testTag("mutable-choix")) {
                item {
                    OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.lf_mutable_nom)) })
                    Text(stringResource(R.string.lf_mutable_prives_exclus), style = MaterialTheme.typography.bodySmall)
                }
                if (torrents.isEmpty()) item { Text(stringResource(R.string.lf_mutable_aucun_torrent)) }
                items(torrents, key = { it.id }) { t ->
                    Row(
                        Modifier.fillMaxWidth().selectable(chosen == t.id, role = Role.RadioButton) { chosen = t.id },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(chosen == t.id, onClick = null)
                        Text(t.name, Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPublish(chosen, name.trim()) }, enabled = chosen.isNotEmpty(), modifier = Modifier.testTag("mutable-confirmer")) {
                Text(stringResource(R.string.lf_mutable_publier_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.lf_mutable_annuler)) } },
    )
}
