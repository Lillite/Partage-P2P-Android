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
import fr.lillite.partage.TorrentFilesModel
import fr.lillite.partage.core.Journal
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
        "1. Dans qBittorrent : Outils › Options › Interface Web, cochez « Interface utilisateur Web ».\n" +
            "2. Notez le port, l'identifiant et le mot de passe. À partir de la version 5.2, vous pouvez à la place " +
            "générer une clé d'API (section « Clé d'API », bouton Générer) et la coller dans le champ du mot de passe : elle commence par qbt_.\n" +
            "3. Seedbox louée : l'adresse et les identifiants sont dans le tableau de bord de l'hébergeur, rubrique qBittorrent." to
            "https://github.com/qbittorrent/qBittorrent/wiki/API-Key-Authentication-(%E2%89%A5v5.2.0)"
    SeedboxKind.TRANSMISSION ->
        "1. Activez l'accès à distance de Transmission (Préférences › À distance, ou rpc_enabled dans settings.json). Port par défaut : 9091.\n" +
            "2. Si un mot de passe est demandé (rpc_authentication_required), utilisez rpc_username et rpc_password.\n" +
            "3. Si Transmission refuse l'appareil, ajoutez son adresse à rpc_whitelist, ou le nom de la seedbox à rpc_host_whitelist. " +
            "Seedbox louée : tout est dans le tableau de bord de l'hébergeur." to
            "https://github.com/transmission/transmission/blob/main/docs/Editing-Configuration-Files.md"
    SeedboxKind.DELUGE ->
        "1. Lancez l'interface web de Deluge (deluge-web, port 8112 par défaut).\n" +
            "2. Il n'y a pas d'identifiant : seulement le mot de passe de l'interface web. S'il n'a jamais été changé, " +
            "c'est « deluge » : changez-le dans l'interface web (Préférences › Interface).\n" +
            "3. Seedbox louée : l'adresse et le mot de passe sont dans le tableau de bord de l'hébergeur, rubrique Deluge." to
            "https://deluge.readthedocs.io/en/latest/devguide/how-to/curl-jsonrpc.html"
    SeedboxKind.RTORRENT ->
        "1. Il faut l'adresse XML-RPC de rTorrent, pas celle de la page ruTorrent : le plus souvent https://votre-seedbox/RPC2.\n" +
            "2. L'identifiant et le mot de passe sont ceux qui protègent cette adresse (souvent les mêmes que pour ruTorrent).\n" +
            "3. Seedbox louée : l'adresse « XML-RPC » ou « RPC2 » est donnée dans le tableau de bord de l'hébergeur." to
            "https://rtorrent-docs.readthedocs.io/en/latest/cmd-ref.html"
    SeedboxKind.FLOOD ->
        "1. L'adresse est celle de la page Flood (port 3000 par défaut).\n" +
            "2. L'identifiant et le mot de passe sont ceux de votre compte Flood (créé au premier lancement).\n" +
            "3. Seedbox louée : tout est dans le tableau de bord de l'hébergeur, rubrique Flood." to
            "https://github.com/jesec/flood"
    SeedboxKind.ARIA2 ->
        "1. aria2 doit tourner avec --enable-rpc ; l'adresse est http://ordinateur:6800/jsonrpc (port 6800 par défaut).\n" +
            "2. Le « mot de passe » est le jeton choisi avec --rpc-secret (sans le préfixe token:). Pas d'identifiant.\n" +
            "3. Pour l'utiliser depuis le téléphone, ajoutez --rpc-listen-all=true." to
            "https://aria2.github.io/manual/en/html/aria2c.html"
    SeedboxKind.SYNOLOGY ->
        "1. Installez Download Station sur le NAS (Centre de paquets). L'adresse est celle de DSM, par exemple https://nas:5001.\n" +
            "2. Utilisez un compte DSM qui a le droit d'utiliser Download Station.\n" +
            "3. Si ce compte a la validation en deux étapes, créez un compte dédié sans elle pour l'appli. Le dossier commence par un dossier partagé (ex. : downloads/films). Le certificat auto-signé livré avec DSM est refusé : installez un certificat valide (Let's Encrypt, dans DSM) ou utilisez l'adresse http:// du réseau local." to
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
        title = { Text(if (initial == null) "Ajouter une seedbox" else "Modifier la seedbox") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Text("Client installé sur la seedbox", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SeedboxKind.entries.forEach { k -> FilterChip(k == kind, { kind = k; result = null }, label = { Text(k.label) }) }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Nom (pour vous)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    url, { url = it; result = null }, label = { Text("Adresse de l'interface web") },
                    placeholder = { Text(kind.example) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                if (!kind.secretOnly) {
                    OutlinedTextField(user, { user = it; result = null }, label = { Text("Identifiant") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(
                    secret, { secret = it; result = null },
                    label = {
                        Text(
                            when (kind) {
                                SeedboxKind.QBITTORRENT -> "Mot de passe ou clé d'API (qbt_…)"
                                SeedboxKind.ARIA2 -> "Jeton secret (rpc-secret)"
                                else -> "Mot de passe"
                            },
                        )
                    },
                    singleLine = true,
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip({ show = !show }, label = { Text(if (show) "Masquer" else "Afficher") })
                    AssistChip({
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                            ?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()?.let { secret = it; result = null }
                    }, label = { Text("Coller") })
                    AssistChip({ help = !help }, label = { Text("Comment obtenir ces informations ?") })
                }
                if (help) {
                    val (steps, link) = guide(kind)
                    Text(steps, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Page officielle", Modifier.clickable { runCatching { uri.openUri(link) } }.padding(vertical = 6.dp),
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
                            { "Échec : " + Journal.redact(it.message ?: "erreur") },
                        )
                        testing = false
                    }
                }, enabled = url.isNotBlank() && !testing) { Text("Tester") }
                TextButton({ onDone(current()) }, enabled = url.isNotBlank()) { Text("Enregistrer") }
            }
        },
        dismissButton = { TextButton({ onDone(null) }) { Text("Annuler") } },
    )
}

private fun describe(i: SeedboxInfo) = "Connexion réussie : ${i.version}" +
    (if (i.defaultFolder.isNotBlank()) "\nDossier par défaut : ${i.defaultFolder}" else "") +
    (if (i.labels.isNotEmpty()) "\nCatégories : ${i.labels.take(8).joinToString()}" else "")

/** Réglages › Seedbox: the list, with add, change, delete. */
@Composable
fun SeedboxSettings(files: TorrentFilesModel) {
    val list by files.seedboxes.list.collectAsState()
    var editing by remember { mutableStateOf<SeedboxConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<SeedboxConfig?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(
            "Une seedbox est un client torrent qui tourne ailleurs (serveur loué, ordinateur, NAS). « Envoyer à ma seedbox » " +
                "lui transmet un torrent pour qu'elle le télécharge à la place du téléphone. Les mots de passe sont chiffrés " +
                "par une clé qui ne quitte jamais le téléphone.",
            style = MaterialTheme.typography.bodySmall,
        )
        list.forEach { c ->
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).clickable { editing = c }) {
                    Text(c.name, fontWeight = FontWeight.SemiBold)
                    Text("${c.kind.label} · ${c.url}", style = MaterialTheme.typography.bodySmall)
                }
                TextButton({ deleting = c }) { Text("Supprimer") }
            }
        }
        TextButton({ adding = true }, Modifier.padding(top = 8.dp)) { Text("Ajouter une seedbox") }
    }
    if (adding) SeedboxEditor(null) { c -> c?.let(files.seedboxes::save); adding = false }
    editing?.let { e -> SeedboxEditor(e) { c -> c?.let(files.seedboxes::save); editing = null } }
    deleting?.let { d ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Supprimer « ${d.name} » ?") },
            text = { Text("L'adresse et le mot de passe enregistrés pour cette seedbox sont effacés du téléphone. Rien ne change sur la seedbox.") },
            confirmButton = { TextButton({ files.seedboxes.remove(d.id); deleting = null }) { Text("Supprimer") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Annuler") } },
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
        title = { Text("Envoyer à ma seedbox") },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Text(step.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(if (step.ready != null) "Le fichier .torrent est envoyé tel quel." else "Le lien magnet est envoyé : la seedbox cherche elle-même les pairs.", style = MaterialTheme.typography.bodySmall)
                list.forEach { c ->
                    Row(Modifier.fillMaxWidth().clickable { picked = if (c.id in ticked) ticked - c.id else ticked + c.id }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(c.id in ticked, { on -> picked = if (on) ticked + c.id else ticked - c.id })
                        Column(Modifier.weight(1f)) {
                            Text(c.name)
                            Text(c.kind.label, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip({ adding = true }, label = { Text("Ajouter une seedbox") })
                    if (ticked.size == 1) AssistChip({ options = !options }, label = { Text("Options d'envoi…") })
                }
                if (options && ticked.size == 1) {
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    val folders = info?.folders.orEmpty()
                    if (folders.isNotEmpty()) {
                        Text("Dossier sur la seedbox", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(folder.isEmpty(), { folder = "" }, label = { Text("Par défaut") })
                            folders.forEach { f -> FilterChip(folder == f, { folder = f }, label = { Text(f) }) }
                        }
                    }
                    // Typing a folder stays possible, as a second choice.
                    OutlinedTextField(folder, { folder = it }, label = { Text("Autre dossier (facultatif)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    val labels = info?.labels.orEmpty()
                    if (first?.kind?.supportsLabel == false) {
                        // aria2 and Download Station keep no label: nothing to choose.
                    } else if (labels.isNotEmpty()) {
                        Text("Catégorie ou étiquette", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(label.isEmpty(), { label = "" }, label = { Text("Aucune") })
                            labels.forEach { l -> FilterChip(label == l, { label = l }, label = { Text(l) }) }
                        }
                    } else {
                        OutlinedTextField(label, { label = it }, label = { Text("Catégorie ou étiquette (facultatif)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) { Text("Ajouter en pause", Modifier.weight(1f)); Switch(paused, { paused = it }) }
                    // Only the clients that have a sequential mode get the switch.
                    if (first?.kind in setOf(SeedboxKind.QBITTORRENT, SeedboxKind.DELUGE, SeedboxKind.FLOOD)) {
                        Row(verticalAlignment = Alignment.CenterVertically) { Text("Téléchargement séquentiel", Modifier.weight(1f)); Switch(sequential, { sequential = it }) }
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
            }, enabled = ticked.isNotEmpty()) { Text("Envoyer") }
        },
        dismissButton = { TextButton(files::cancel) { Text("Annuler") } },
    )
}
