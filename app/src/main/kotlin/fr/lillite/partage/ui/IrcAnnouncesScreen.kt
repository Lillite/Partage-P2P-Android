package fr.lillite.partage.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.irc.IrcAnnounces
import fr.lillite.partage.irc.IrcFeed
import fr.lillite.partage.search.irc.AutodlTracker
import fr.lillite.partage.search.irc.IrcAnnounceClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.UUID

private const val IRC_REFRESH_MS = 2_000L

/** The longest definition read from a file (the engine refuses longer ones too). */
private const val MAX_DEFINITION = 256 * 1024

/**
 * LF-22: the IRC announce sources: each one's state and switch, adding one from an autodl
 * definition file (system picker, never a path typed), its settings (secrets masked, never shown
 * again) and its log. LF-23: nothing here sends anything to a DHT or a chat.
 */
@Composable
fun IrcAnnouncesScreen(vm: MainViewModel) {
    val engines = vm.engines
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var feeds by remember { mutableStateOf(emptyList<IrcFeed>()) }
    var why by remember { mutableStateOf<String?>(null) }
    var states by remember { mutableStateOf(emptyMap<String, IrcAnnounceClient.State?>()) }
    var loaded by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var logOf by rememberSaveable { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    WhileVisible(tick) {
        while (true) {
            withContext(Dispatchers.IO) {
                feeds = engines.ircStore.feeds()
                states = feeds.associate { it.id to engines.ircAnnounces.state(it.id) }
                why = engines.ircBlocked()
            }
            loaded = true
            delay(IRC_REFRESH_MS)
        }
    }
    val badFile = stringResource(R.string.irc_annonces_fichier_illisible)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val made = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { readAtMost(it, MAX_DEFINITION + 1) } ?: error(badFile)
                    require(bytes.size <= MAX_DEFINITION) { badFile }
                    val feed = IrcFeed.from(UUID.randomUUID().toString(), bytes.toString(Charsets.UTF_8), "partage" + (1000..9999).random()).getOrThrow()
                    engines.ircStore.save(feed)
                    feed
                }
            }
            made.onSuccess {
                error = null
                editing = it.id
                tick++
            }.onFailure { error = if (it is AutodlTracker.Invalid) "$badFile (${it.message})" else badFile }
        }
    }
    val e = editing?.let { id -> feeds.firstOrNull { it.id == id } }
    val l = logOf?.let { id -> feeds.firstOrNull { it.id == id } }
    // OA-93: the gesture closes the source open as its button does; the list comes back where it was left
    androidx.activity.compose.BackHandler(enabled = e != null || l != null) { if (e != null) editing = null else logOf = null }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    when {
        e != null -> IrcFeedEditor(e, onBack = { editing = null }, onSave = { f ->
            scope.launch {
                vm.saving {
                    engines.ircStore.save(f)
                    engines.applyIrc()
                }
                tick++
            }
            editing = null
        }, onDelete = {
            scope.launch {
                vm.saving {
                    engines.ircStore.remove(e.id)
                    engines.applyIrc()
                }
                tick++
            }
            editing = null
        })

        l != null -> IrcFeedLog(engines.ircAnnounces, l) { logOf = null }

        // not before the sources are read: a shorter list would forget where it was left
        loaded -> LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("irc-annonces"), state = listState) {
            item {
                Text(stringResource(R.string.irc_annonces_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                why?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("irc-annonces-etat")) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("irc-annonces-erreur")) }
                Button({ pick.launch(arrayOf("*/*")) }, Modifier.padding(vertical = 8.dp).testTag("irc-annonces-ajouter")) { Text(stringResource(R.string.irc_annonces_ajouter)) }
                if (feeds.isEmpty()) Text(stringResource(R.string.irc_annonces_aucune), Modifier.padding(vertical = 8.dp).testTag("irc-annonces-vide"))
            }
            itemsByKey(feeds, key = { it.id }) { f ->
                IrcFeedCard(f, states[f.id], onSwitch = { on ->
                    scope.launch {
                        vm.saving {
                            engines.ircStore.save(f.copy(enabled = on))
                            engines.applyIrc()
                        }
                        tick++
                    }
                }, onEdit = { editing = f.id }, onLog = { logOf = f.id })
            }
        }
    }
}

@Composable
private fun IrcFeedCard(f: IrcFeed, running: IrcAnnounceClient.State?, onSwitch: (Boolean) -> Unit, onEdit: () -> Unit, onLog: () -> Unit) {
    val missing = f.missing()
    val state = when {
        f.tracker().isFailure -> stringResource(R.string.irc_annonces_definition_illisible)

        missing.isNotEmpty() -> stringResource(R.string.irc_annonces_manque, missing.joinToString(", "))

        !f.enabled -> stringResource(R.string.irc_annonces_coupee)

        else -> when (running) {
            IrcAnnounceClient.State.CONNECTED -> stringResource(R.string.irc_annonces_connectee)
            IrcAnnounceClient.State.CONNECTING -> stringResource(R.string.irc_annonces_connexion)
            IrcAnnounceClient.State.WAITING -> stringResource(R.string.irc_annonces_attente)
            else -> stringResource(R.string.irc_annonces_arretee)
        }
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("irc-annonce-source")) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.switchRow(f.enabled, onChange = onSwitch).testTag("irc-annonce-active"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(f.title(), style = MaterialTheme.typography.titleSmall)
                    Text(fr.lillite.partage.i18n.appText(R.string.irc_annonces_adresse, f.host, f.port, f.channels.joinToString(", ")), style = MaterialTheme.typography.bodySmall)
                    Text(state, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("irc-annonce-etat"))
                }
                Switch(f.enabled, null, RowControl)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onEdit, Modifier.testTag("irc-annonce-modifier")) { Text(stringResource(R.string.irc_annonces_modifier)) }
                TextButton(onLog, Modifier.testTag("irc-annonce-journal")) { Text(stringResource(R.string.irc_annonces_journal)) }
            }
        }
    }
}

@Composable
private fun IrcFeedLog(service: IrcAnnounces, f: IrcFeed, onBack: () -> Unit) {
    var lines by remember(f.id) { mutableStateOf(emptyList<IrcAnnounces.Entry>()) }
    WhileVisible(f.id) {
        while (true) {
            lines = service.log(f.id)
            delay(IRC_REFRESH_MS)
        }
    }
    val time = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        TextButton(onBack, Modifier.testTag("irc-annonce-retour")) { Text(stringResource(R.string.irc_annonces_retour)) }
        Text(f.title(), style = MaterialTheme.typography.titleSmall)
        if (lines.isEmpty()) Text(stringResource(R.string.irc_annonces_journal_vide), Modifier.padding(vertical = 8.dp))
        LazyColumn(Modifier.fillMaxSize().testTag("irc-annonce-lignes")) {
            items(lines.asReversed()) { e -> Text("${time.format(Date(e.at))}  ${e.text}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp)) }
        }
    }
}

/** One source's settings. A secret left empty keeps the one kept (it is never shown again). */
@Composable
private fun IrcFeedEditor(f: IrcFeed, onBack: () -> Unit, onSave: (IrcFeed) -> Unit, onDelete: () -> Unit) {
    val tracker = remember(f.definition) { f.tracker().getOrNull() }
    var host by rememberSaveable(f.id) { mutableStateOf(f.host) }
    var port by rememberSaveable(f.id) { mutableStateOf(f.port.toString()) }
    var tls by rememberSaveable(f.id) { mutableStateOf(f.tls) }
    var nick by rememberSaveable(f.id) { mutableStateOf(f.nick) }
    // secrets typed never go to the saved state of the activity (a bundle in clear): remember only
    var nickServ by remember(f.id) { mutableStateOf("") }
    var serverPass by remember(f.id) { mutableStateOf("") }
    var channels by rememberSaveable(f.id) { mutableStateOf(f.channels.joinToString(", ")) }
    var announcers by rememberSaveable(f.id) { mutableStateOf(f.announcers.joinToString(", ")) }
    var perform by rememberSaveable(f.id) { mutableStateOf(f.perform.joinToString("\n")) }
    var match by rememberSaveable(f.id) { mutableStateOf(f.match) }
    var except by rememberSaveable(f.id) { mutableStateOf(f.except) }
    var cats by rememberSaveable(f.id) { mutableStateOf(f.categories) }
    var min by rememberSaveable(f.id) { mutableStateOf(f.minSizeMb?.toString().orEmpty()) }
    var max by rememberSaveable(f.id) { mutableStateOf(f.maxSizeMb?.toString().orEmpty()) }
    var auto by rememberSaveable(f.id) { mutableStateOf(f.autoAdd) }
    var paused by rememberSaveable(f.id) { mutableStateOf(f.startPaused) }
    var category by rememberSaveable(f.id) { mutableStateOf(f.category) }
    val options = remember(f.id) { mutableStateOf(emptyMap<String, String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val fields = tracker?.settings.orEmpty().filter { it.type == "textbox" || it.type == "integer" }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).testTag("irc-annonce-edition")) {
        TextButton(onBack, Modifier.testTag("irc-annonce-retour")) { Text(stringResource(R.string.irc_annonces_retour)) }
        Text(f.title(), style = MaterialTheme.typography.titleMedium)
        tracker?.descriptions?.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Field(stringResource(R.string.irc_annonces_serveur), host, "irc-annonce-serveur") { host = it.trim() }
        Field(stringResource(R.string.irc_annonces_port), port, "irc-annonce-port", number = true) { port = it.filter(Char::isDigit).take(5) }
        Line(stringResource(R.string.irc_annonces_tls), stringResource(R.string.irc_annonces_tls_aide), tls) { tls = it }
        Field(stringResource(R.string.irc_annonces_pseudo), nick, "irc-annonce-pseudo") { nick = it.filterNot(Char::isWhitespace).take(IrcFeed.MAX_NICK) }
        Secret(stringResource(R.string.irc_annonces_nickserv), nickServ, f.nickServPassword.isNotEmpty(), "irc-annonce-nickserv") { nickServ = it }
        Secret(stringResource(R.string.irc_annonces_mdp_serveur), serverPass, f.serverPassword.isNotEmpty(), "irc-annonce-mdp-serveur") { serverPass = it }
        Field(stringResource(R.string.irc_annonces_salons), channels, "irc-annonce-salons") { channels = it }
        Field(stringResource(R.string.irc_annonces_annonceurs), announcers, "irc-annonce-annonceurs") { announcers = it }
        Field(stringResource(R.string.irc_annonces_commandes), perform, "irc-annonce-commandes", single = false) { perform = it }
        if (fields.isNotEmpty()) Text(stringResource(R.string.irc_annonces_reglages_definition), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
        fields.forEach { s -> OptionField(s, f.options[s.name].orEmpty(), options.value[s.name]) { options.value = options.value + (s.name to it) } }
        Text(stringResource(R.string.irc_annonces_filtres), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp))
        Text(stringResource(R.string.irc_annonces_filtres_aide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field(stringResource(R.string.irc_annonces_noms), match, "irc-annonce-noms") { match = it }
        Field(stringResource(R.string.irc_annonces_sauf), except, "irc-annonce-sauf") { except = it }
        Field(stringResource(R.string.irc_annonces_categories), cats, "irc-annonce-categories") { cats = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(stringResource(R.string.irc_annonces_min), min, "irc-annonce-min", number = true, modifier = Modifier.weight(1f)) { min = it.filter(Char::isDigit).take(9) }
            Field(stringResource(R.string.irc_annonces_max), max, "irc-annonce-max", number = true, modifier = Modifier.weight(1f)) { max = it.filter(Char::isDigit).take(9) }
        }
        Line(stringResource(R.string.irc_annonces_auto), stringResource(R.string.irc_annonces_auto_aide), auto) { auto = it }
        Line(stringResource(R.string.irc_annonces_pause), stringResource(R.string.irc_annonces_pause_aide), paused) { paused = it }
        Field(stringResource(R.string.irc_annonces_categorie), category, "irc-annonce-categorie") { category = it.trim() }
        Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({
                onSave(f.copy(
                    host = host.ifEmpty { f.host }, port = port.toIntOrNull()?.takeIf { it in 1..65535 } ?: f.port, tls = tls,
                    nick = nick.ifEmpty { f.nick }, nickServPassword = oneLine(nickServ).ifEmpty { f.nickServPassword },
                    serverPassword = oneLine(serverPass).ifEmpty { f.serverPassword },
                    channels = list(channels).filter { AutodlTracker.ircWord(it) }.ifEmpty { f.channels },
                    announcers = list(announcers).filter { AutodlTracker.ircWord(it) }.ifEmpty { f.announcers },
                    perform = perform.lines().map { it.trim() }.filter { it.isNotEmpty() },
                    options = f.options + options.value.mapValues { oneLine(it.value) }.filterValues { it.isNotEmpty() },
                    match = match, except = except, categories = cats, minSizeMb = min.toLongOrNull(), maxSizeMb = max.toLongOrNull(),
                    autoAdd = auto, startPaused = paused, category = category,
                ))
            }, Modifier.testTag("irc-annonce-enregistrer")) { Text(stringResource(R.string.irc_annonces_enregistrer)) }
            OutlinedButton({ confirmDelete = true }, Modifier.testTag("irc-annonce-supprimer")) { Text(stringResource(R.string.irc_annonces_supprimer)) }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.irc_annonces_supprimer_titre)) },
        text = { Text(stringResource(R.string.irc_annonces_supprimer_texte)) },
        confirmButton = {
            TextButton({
                confirmDelete = false
                onDelete()
            }, Modifier.testTag("irc-annonce-supprimer-ok")) { Text(stringResource(R.string.irc_annonces_supprimer)) }
        },
        dismissButton = { TextButton({ confirmDelete = false }) { Text(stringResource(R.string.irc_annonces_annuler)) } },
    )
}

/** At most [max] bytes of [input] (InputStream.readNBytes is API 33). */
private fun readAtMost(input: java.io.InputStream, max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    while (out.size() < max) {
        val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** A value pasted with a line break keeps its first line only, trimmed (it goes into IRC lines and links). */
private fun oneLine(s: String) = s.lineSequence().firstOrNull().orEmpty().trim()

private fun list(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }

@Composable
private fun Field(label: String, value: String, tag: String, number: Boolean = false, single: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth(), set: (String) -> Unit) {
    OutlinedTextField(
        value, set, modifier.padding(vertical = 4.dp).testTag(tag), label = { Text(label) }, singleLine = single,
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
    )
}

/** A secret: typed, never shown back; « kept » says one is there. */
@Composable
private fun Secret(label: String, value: String, kept: Boolean, tag: String, set: (String) -> Unit) {
    OutlinedTextField(
        value, set, Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag(tag), label = { Text(label) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        supportingText = if (kept) { { Text(stringResource(R.string.irc_annonces_secret_garde)) } } else null,
    )
}

@Composable
private fun OptionField(s: AutodlTracker.Setting, kept: String, typed: String?, set: (String) -> Unit) {
    if (IrcFeed.isSecret(s)) Secret(s.name, typed.orEmpty(), kept.isNotEmpty(), "irc-annonce-option-${s.name}", set)
    else Field(s.name, typed ?: kept.ifEmpty { s.defaultValue }, "irc-annonce-option-${s.name}", number = s.type == "integer", set = set)
}

@Composable
private fun Line(title: String, help: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().switchRow(on, onChange = set).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null, RowControl)
    }
}
