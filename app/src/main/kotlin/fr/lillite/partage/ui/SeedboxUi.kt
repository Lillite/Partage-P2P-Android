package fr.lillite.partage.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.TorrentFilesModel
import fr.lillite.partage.core.Journal
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxInfo
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.Seedboxes
import fr.lillite.partage.search.seedbox.SendOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How to get the address and the credentials of each client, with its official page (checked). */
private fun guide(kind: SeedboxKind): Pair<String, String> = when (kind) {
    SeedboxKind.QBITTORRENT ->
        appText(R.string.bt_seedboxui_qbittorrent_outils_options) to
            "https://github.com/qbittorrent/qBittorrent/wiki/API-Key-Authentication-(%E2%89%A5v5.2.0)"
    SeedboxKind.TRANSMISSION ->
        appText(R.string.bt_seedboxui_activez_acces_distance) to
            "https://github.com/transmission/transmission/blob/main/docs/Editing-Configuration-Files.md"
    SeedboxKind.DELUGE ->
        appText(R.string.bt_seedboxui_lancez_interface_web) to
            "https://deluge.readthedocs.io/en/latest/devguide/how-to/curl-jsonrpc.html"
    SeedboxKind.RTORRENT ->
        appText(R.string.bt_seedboxui_faut_adresse_xml) to
            "https://rtorrent-docs.readthedocs.io/en/latest/cmd-ref.html"
    SeedboxKind.FLOOD ->
        appText(R.string.bt_seedboxui_adresse_celle_page) to
            "https://github.com/jesec/flood"
    SeedboxKind.ARIA2 ->
        appText(R.string.bt_seedboxui_aria_doit_tourner) to
            "https://aria2.github.io/manual/en/html/aria2c.html"
    SeedboxKind.SYNOLOGY ->
        appText(R.string.bt_seedboxui_installez_download_station) to
            "https://global.download.synology.com/download/Document/Software/DeveloperGuide/Package/DownloadStation/All/enu/Synology_Download_Station_Web_API.pdf"
}

/** Adding or changing one seedbox, with « Tester la connexion ». [onDone] null = cancelled. */
@Composable
fun SeedboxEditor(initial: SeedboxConfig?, onDone: (SeedboxConfig?) -> Unit) {
    var kind by remember { mutableStateOf(initial?.kind ?: SeedboxKind.QBITTORRENT) }
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var user by remember { mutableStateOf(initial?.username.orEmpty()) }
    var secret by remember { mutableStateOf(initial?.secret.orEmpty()) }
    var show by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(initial == null) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val uri = LocalUriHandler.current

    fun current() = SeedboxConfig(
        id = initial?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.trim().ifEmpty { kind.label },
        kind = kind, url = url.trim(), username = if (kind.secretOnly) "" else user.trim(), secret = secret,
        defaults = initial?.defaults ?: SendOptions(),
        // LE-44, LE-45: an edit keeps the trusted certificate (unless the address changed) and the finish notification
        certPin = initial?.certPin?.takeIf { url.trim() == initial.url } ?: "",
        notifyFinished = initial?.notifyFinished ?: false,
    )

    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(if (initial == null) appText(R.string.bt_seedboxui_ajouter_seedbox) else appText(R.string.bt_seedboxui_modifier_seedbox)) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Text(appText(R.string.bt_seedboxui_client_installe_seedbox), style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SeedboxKind.entries.forEach { k -> FilterChip(k == kind, { kind = k; result = null }, label = { Text(k.label) }) }
                }
                OutlinedTextField(name, { name = it }, label = { Text(appText(R.string.bt_seedboxui_nom_vous)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    url, { url = it; result = null }, label = { Text(appText(R.string.bt_seedboxui_adresse_interface_web)) },
                    placeholder = { Text(kind.example) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                if (!kind.secretOnly) {
                    OutlinedTextField(user, { user = it; result = null }, label = { Text(appText(R.string.bt_seedboxui_identifiant)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(
                    secret, { secret = it; result = null },
                    label = {
                        Text(
                            when (kind) {
                                SeedboxKind.QBITTORRENT -> appText(R.string.bt_seedboxui_mot_passe_cle)
                                SeedboxKind.ARIA2 -> appText(R.string.bt_seedboxui_jeton_secret_rpc)
                                else -> appText(R.string.bt_seedboxui_mot_passe)
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip({ show = !show }, label = { Text(if (show) appText(R.string.bt_seedboxui_masquer) else appText(R.string.bt_seedboxui_afficher)) })
                    AssistChip({
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                            ?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.let { secret = it; result = null }
                    }, label = { Text(appText(R.string.bt_seedboxui_coller)) })
                    AssistChip({ help = !help }, label = { Text(appText(R.string.bt_seedboxui_comment_obtenir_ces)) })
                }
                if (help) {
                    val (steps, link) = guide(kind)
                    Text(steps, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                    Text(
                        appText(R.string.bt_seedboxui_page_officielle), Modifier.clickable { runCatching { uri.openUri(link) } }.padding(vertical = 6.dp),
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                    )
                }
                if (testing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                result?.let { Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Row {
                TextButton({
                    testing = true; result = null
                    scope.launch {
                        result = runCatching { withContext(Dispatchers.IO) { Seedboxes.client(current()).test() } }.fold(
                            { describe(it) },
                            { appText(R.string.bt_seedboxui_echec, Journal.redact(it.message ?: appText(R.string.bt_torrentfileactions_erreur))) },
                        )
                        testing = false
                    }
                }, enabled = url.isNotBlank() && !testing) { Text(appText(R.string.bt_seedboxui_tester)) }
                TextButton({ onDone(current()) }, enabled = url.isNotBlank()) { Text(appText(R.string.bt_btautomationparts_enregistrer)) }
            }
        },
        dismissButton = { TextButton({ onDone(null) }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
    )
}

private fun describe(i: SeedboxInfo) = appText(R.string.bt_seedboxui_connexion_reussie, i.version) +
    (if (i.defaultFolder.isNotBlank()) appText(R.string.bt_seedboxui_dossier_defaut, i.defaultFolder) else "") +
    (if (i.labels.isNotEmpty()) appText(R.string.bt_seedboxui_categories, i.labels.take(8).joinToString()) else "")

/** Réglages › Seedbox: the list, with add, change, delete. */
@Composable
fun SeedboxSettings(files: TorrentFilesModel) {
    val list by files.seedboxes.list.collectAsState()
    var editing by remember { mutableStateOf<SeedboxConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SeedboxConfig?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            appText(R.string.bt_seedboxui_seedbox_client_torrent),
            style = MaterialTheme.typography.bodySmall,
        )
        list.forEach { c ->
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { editing = c }) {
                    Text(c.name, fontWeight = FontWeight.SemiBold)
                    Text("${c.kind.label} · ${c.url}", style = MaterialTheme.typography.bodySmall)
                }
                TextButton({ deleting = c }) { Text(appText(R.string.bt_seedboxui_supprimer)) }
            }
        }
        TextButton({ adding = true }, Modifier.padding(top = 8.dp)) { Text(appText(R.string.bt_seedboxui_ajouter_seedbox)) }
    }
    if (adding) SeedboxEditor(null) { c -> c?.let(files.seedboxes::save); adding = false }
    editing?.let { e -> SeedboxEditor(e) { c -> c?.let(files.seedboxes::save); editing = null } }
    deleting?.let { d ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(appText(R.string.bt_seedboxui_supprimer2, d.name)) },
            text = { Text(appText(R.string.bt_seedboxui_adresse_mot_passe)) },
            confirmButton = { TextButton({ files.seedboxes.remove(d.id); deleting = null }) { Text(appText(R.string.bt_seedboxui_supprimer)) } },
            dismissButton = { TextButton({ deleting = null }) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
        )
    }
}

/** The choice of seedboxes and options when sending one torrent. */
@Composable
fun SeedboxSendDialog(files: TorrentFilesModel, step: TorrentFilesModel.Step.Seedbox) {
    val list by files.seedboxes.list.collectAsState()
    var adding by remember { mutableStateOf(false) }
    val default = files.seedboxes.lastUsed?.takeIf { id -> list.any { it.id == id } } ?: list.firstOrNull()?.id
    var picked by remember { mutableStateOf(setOfNotNull(default)) }
    // A seedbox deleted meanwhile drops out; with nothing left, the default one is ticked.
    val ticked = picked.filter { id -> list.any { it.id == id } }.toSet().ifEmpty { setOfNotNull(default) }
    var options by remember { mutableStateOf(false) }
    val first = list.firstOrNull { it.id in ticked }
    var folder by remember(first?.id) { mutableStateOf(first?.defaults?.folder.orEmpty()) }
    var label by remember(first?.id) { mutableStateOf(first?.defaults?.label.orEmpty()) }
    var paused by remember(first?.id) { mutableStateOf(first?.defaults?.paused ?: false) }
    var sequential by remember(first?.id) { mutableStateOf(first?.defaults?.sequential ?: false) }
    var info by remember(first?.id) { mutableStateOf<SeedboxInfo?>(null) }
    var loading by remember(first?.id) { mutableStateOf(false) }
    // The folders and categories of the ticked seedbox, read when the options are opened.
    LaunchedEffect(first?.id, options) {
        if (options && info == null && first != null) {
            loading = true
            info = runCatching { withContext(Dispatchers.IO) { Seedboxes.client(first).test() } }.getOrNull()
            loading = false
        }
    }

    if (list.isEmpty() || adding) {
        SeedboxEditor(null) { c ->
            adding = false
            if (c != null) { files.seedboxes.save(c); picked = setOf(c.id) } else if (list.isEmpty()) files.cancel()
        }
        return
    }
    AlertDialog(
        onDismissRequest = files::cancel,
        title = { Text(appText(R.string.bt_seedboxui_envoyer_seedbox)) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Text(step.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(if (step.ready != null) appText(R.string.bt_seedboxui_fichier_torrent_envoye) else appText(R.string.bt_seedboxui_lien_magnet_envoye), style = MaterialTheme.typography.bodySmall)
                list.forEach { c ->
                    Row(Modifier.fillMaxWidth().checkRow(c.id in ticked) { on -> picked = if (on) ticked + c.id else ticked - c.id }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(c.id in ticked, null, RowControl)
                        Column(Modifier.weight(1f)) {
                            Text(c.name)
                            Text(c.kind.label, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip({ adding = true }, label = { Text(appText(R.string.bt_seedboxui_ajouter_seedbox)) })
                    if (ticked.size == 1) AssistChip({ options = !options }, label = { Text(appText(R.string.bt_seedboxui_options_envoi)) })
                }
                if (options && ticked.size == 1) {
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    val folders = info?.folders.orEmpty()
                    if (folders.isNotEmpty()) {
                        Text(appText(R.string.bt_seedboxui_dossier_seedbox), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(folder.isEmpty(), { folder = "" }, label = { Text(appText(R.string.bt_seedboxui_defaut)) })
                            folders.forEach { f -> FilterChip(folder == f, { folder = f }, label = { Text(f) }) }
                        }
                    }
                    // Typing a folder stays possible, as a second choice.
                    OutlinedTextField(folder, { folder = it }, label = { Text(appText(R.string.bt_seedboxui_autre_dossier_facultatif)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    val labels = info?.labels.orEmpty()
                    if (first?.kind?.supportsLabel == false) {
                        // aria2 and Download Station keep no label: nothing to choose.
                    } else if (labels.isNotEmpty()) {
                        Text(appText(R.string.bt_seedboxui_categorie_etiquette), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(label.isEmpty(), { label = "" }, label = { Text(appText(R.string.bt_seedboxui_aucune)) })
                            labels.forEach { l -> FilterChip(label == l, { label = l }, label = { Text(l) }) }
                        }
                    } else {
                        OutlinedTextField(label, { label = it }, label = { Text(appText(R.string.bt_seedboxui_categorie_etiquette_facultatif)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    Row(Modifier.switchRow(paused) { paused = it }, verticalAlignment = Alignment.CenterVertically) { Text(appText(R.string.bt_seedboxui_ajouter_pause), Modifier.weight(1f))
                        Switch(paused, null, RowControl) }
                    // Only the clients that have a sequential mode get the switch.
                    if (first?.kind in setOf(SeedboxKind.QBITTORRENT, SeedboxKind.DELUGE, SeedboxKind.FLOOD)) {
                        Row(Modifier.switchRow(sequential) { sequential = it }, verticalAlignment = Alignment.CenterVertically) {
                            Text(appText(R.string.bt_seedboxui_telechargement_sequentiel), Modifier.weight(1f))
                            Switch(sequential, null, RowControl)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton({
                val targets = list.filter { it.id in ticked }
                val chosen = SendOptions(folder.trim(), label.trim(), paused, sequential)
                // The options chosen become this seedbox's defaults for the next sends.
                if (options && targets.size == 1 && chosen != targets[0].defaults) files.seedboxes.save(targets[0].copy(defaults = chosen))
                files.sendToSeedboxes(targets) { c -> if (options && targets.size == 1) chosen else c.defaults }
            }, enabled = ticked.isNotEmpty()) { Text(appText(R.string.bt_seedboxui_envoyer)) }
        },
        dismissButton = { TextButton(files::cancel) { Text(appText(R.string.bt_addtorrentscreen_annuler)) } },
    )
}
