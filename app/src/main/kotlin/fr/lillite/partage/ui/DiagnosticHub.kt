@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticFile.Part
import fr.lillite.partage.core.DiagnosticFile.Preset
import fr.lillite.partage.core.Journal
import fr.lillite.partage.diag.DiagnosticExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Title of the single page, in Réglages and in its own header (JD-1). */
const val DIAGNOSTIC_TITLE = "Journal, plantages et rapports"

/** The four parts of the page, in order (JD-4). */
enum class HubPart(val label: String) { CREATE("Créer le fichier"), CRASHES("Plantages"), HEALTH("Santé de l'appli"), JOURNAL("Journal en direct") }

/** Old pages of Réglages and where they land on the single page (JD-2). */
fun hubFocus(page: String): HubPart = when (page) {
    "crashes" -> HubPart.CRASHES
    "health" -> HubPart.HEALTH
    else -> HubPart.CREATE
}

/** One crash report as the list shows it, read off the main thread (JD-22). */
data class CrashRow(val file: File, val title: String, val summary: String)

/**
 * The choices of the file (JD-6 to JD-12), kept for the whole page: the parts of Santé and
 * Plantages set them (« Signaler un bug », « Signaler ce plantage ») and the part « Créer le
 * fichier » shows them.
 */
class ComposerState(parts: Set<Part>, clean: Boolean, gzip: Boolean, crash: File? = null) {
    var parts by mutableStateOf(parts)
    var clean by mutableStateOf(clean)
    var gzip by mutableStateOf(gzip)
    var description by mutableStateOf("")
    /** null = every crash report (the last 10). */
    var crash by mutableStateOf(crash)
    var ready by mutableStateOf<DiagnosticExport.Ready?>(null)
    var saved by mutableStateOf<DiagnosticExport.Saved?>(null)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
}

/**
 * « Journal, plantages et rapports » (cahier JD): what were four pages (Journal et diagnostic,
 * Rapports de plantage, Santé de l'appli, Signaler un bug) on one page that scrolls, with
 * shortcuts to each part and nothing left out.
 */
@Composable
fun DiagnosticHubScreen(vm: MainViewModel, start: String) {
    val settings by vm.settings.collectAsState()
    val state = remember {
        ComposerState(DiagnosticFile.Part.parse(settings.diagnosticParts), settings.diagnosticClean, settings.diagnosticGzip).also {
            if (start == "bug") it.parts = Preset.BUG.parts
        }
    }
    var open by rememberSaveable { mutableStateOf(HubPart.entries.map { it.name }.toSet()) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var crashes by remember { mutableStateOf<List<CrashRow>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(reload) { crashes = withContext(Dispatchers.IO) { crashRows(vm) } }
    val anomalies by Journal.anomalies.collectAsState()
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var filtered by remember { mutableStateOf<List<Journal.Event>?>(null) }
    var detail by remember { mutableStateOf<Journal.Event?>(null) }
    WhileVisible {
        while (true) { lines = withContext(Dispatchers.Default) { Journal.recent().asReversed() }; kotlinx.coroutines.delay(2000) }
    }
    detail?.let { EventDetailDialog(it) { detail = null } }

    /** First item of each part, to scroll there (the shortcuts are above the list). */
    fun indexOf(p: HubPart): Int {
        var i = 0
        for (h in HubPart.entries) {
            if (h == p) return i
            i += 1 + if (h.name !in open) 0 else when (h) {
                HubPart.CREATE -> 1
                HubPart.CRASHES -> 1 + (crashes?.size ?: 0)
                HubPart.HEALTH -> 2 + anomalies.size
                HubPart.JOURNAL -> 1 + (filtered?.size ?: lines.size)
            }
        }
        return 0
    }
    fun go(p: HubPart) { open = open + p.name; scope.launch { list.animateScrollToItem(indexOf(p)) } }
    LaunchedEffect(Unit) { hubFocus(start).takeIf { it != HubPart.CREATE }?.let { go(it) } }

    Column(Modifier.fillMaxSize().testTag("diagnostic")) {
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HubPart.entries.forEach { p ->
                val n = when (p) { HubPart.CRASHES -> crashes?.size ?: 0; HubPart.HEALTH -> anomalies.size; else -> 0 }
                FilterChip(false, { go(p) }, { Text(p.label + if (n > 0) " ($n)" else "") })
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list) {
            hubHeader(HubPart.CREATE, open) { open = it }
            if (HubPart.CREATE.name in open) item(key = "composer") { DiagnosticComposer(vm, state, crashes.orEmpty(), fromCrashOffer = false) }

            hubHeader(HubPart.CRASHES, open) { open = it }
            if (HubPart.CRASHES.name in open) crashItems(vm, crashes, { reload++ }) { row ->
                state.parts = Preset.BUG.parts; state.crash = row.file; state.ready = null
                go(HubPart.CREATE)
            }

            hubHeader(HubPart.HEALTH, open) { open = it }
            if (HubPart.HEALTH.name in open) healthItems(anomalies) {
                state.parts = Preset.BUG.parts; state.ready = null
                go(HubPart.CREATE)
            }

            hubHeader(HubPart.JOURNAL, open) { open = it }
            if (HubPart.JOURNAL.name in open) journalItems(vm, lines, filtered, { filtered = it }, { detail = it }, { lines = emptyList() }) {
                state.parts = Preset.ALL.parts; state.ready = null
                go(HubPart.CREATE)
            }
        }
    }
}

private fun crashRows(vm: MainViewModel): List<CrashRow> = runCatching {
    vm.crashes.list().map { f -> CrashRow(f, f.name.removeSuffix(".txt"), runCatching { f.useLines { it.drop(1).firstOrNull().orEmpty() } }.getOrDefault("")) }
}.getOrDefault(emptyList())

/** Header of a part, touched to fold or unfold it (JD-5). */
private fun LazyListScope.hubHeader(p: HubPart, open: Set<String>, set: (Set<String>) -> Unit) {
    item(key = "h-" + p.name) {
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().clickable { set(if (p.name in open) open - p.name else open + p.name) }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(p.label, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(if (p.name in open) "Replier" else "Déplier", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * « Créer le fichier » (JD-6 to JD-21): the parts to tick, cleaning and compression, the
 * preview, then Downloads, a place picked in Android's picker, the share menu, the relay or a
 * GitHub ticket.
 */
@Composable
fun DiagnosticComposer(vm: MainViewModel, s: ComposerState, crashes: List<CrashRow>, fromCrashOffer: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val export = remember { vm.diagnosticExport() }
    val bug = remember { vm.bugReport() }
    var openPart by remember { mutableIntStateOf(-1) }

    fun choice() = DiagnosticExport.Choice(s.parts, s.clean, s.gzip, s.description, s.crash)
    fun choose(parts: Set<Part> = s.parts, clean: Boolean = s.clean, gzip: Boolean = s.gzip) {
        s.parts = parts; s.clean = clean; s.gzip = gzip; s.ready = null; s.saved = null
        if (!fromCrashOffer) vm.updateUiOnly { it.copy(diagnosticParts = parts.sortedBy { p -> p.ordinal }.mapTo(LinkedHashSet()) { p -> p.id }, diagnosticClean = clean, diagnosticGzip = gzip) }
    }
    fun prepare() {
        s.busy = true; s.message = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { export.prepare(choice()) } }
                .onSuccess { s.ready = it }
                .onFailure { s.message = "Fichier impossible à créer : ${it.message ?: it.javaClass.simpleName}" }
            s.busy = false
        }
    }
    fun handled() { if (fromCrashOffer) vm.crashes.reportHandled() }
    fun saved(r: Result<DiagnosticExport.Saved>) {
        r.onSuccess { s.saved = it; s.message = "Enregistré : ${it.where}"; handled() }
            .onFailure { s.message = "Enregistrement impossible : ${it.message ?: it.javaClass.simpleName}" }
    }
    val pickPlain = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val r = s.ready; if (uri != null && r != null) scope.launch { saved(runCatching { withContext(Dispatchers.IO) { export.saveTo(r, uri) } }) }
    }
    val pickGz = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        val r = s.ready; if (uri != null && r != null) scope.launch { saved(runCatching { withContext(Dispatchers.IO) { export.saveTo(r, uri) } }) }
    }
    fun pick(r: DiagnosticExport.Ready) = runCatching { if (r.gzip) pickGz.launch(r.name) else pickPlain.launch(r.name) }
        .onFailure { s.message = "Le sélecteur de fichiers d'Android ne s'ouvre pas sur ce téléphone." }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("composer")) {
        Text(
            "Coche ce que le fichier doit contenir, puis prépare-le : tu le verras avant de l'enregistrer sur le téléphone ou de l'envoyer. " +
                "Les mots de passe, clés et passkeys sont toujours masqués, et rien qui désigne un tracker privé n'y figure.",
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val current = Preset.of(s.parts)
            Preset.entries.forEach { p -> FilterChip(current == p, { choose(parts = p.parts) }, { Text(p.label) }) }
        }
        Part.entries.forEach { p ->
            Row(Modifier.fillMaxWidth().clickable { choose(parts = if (p in s.parts) s.parts - p else s.parts + p) }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(p in s.parts, { v -> choose(parts = if (v) s.parts + p else s.parts - p) })
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(p.title)
                    Text(p.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (p == Part.DESCRIPTION && p in s.parts) OutlinedTextField(
                s.description, { s.description = it; s.ready = null }, Modifier.fillMaxWidth().heightIn(min = 100.dp).padding(start = 12.dp),
                label = { Text("Ce qui s'est passé (facultatif)") },
            )
            if (p == Part.CRASHES && p in s.parts && crashes.isNotEmpty()) FlowRow(Modifier.padding(start = 48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(s.crash == null, { s.crash = null; s.ready = null }, { Text("Tous (les 10 derniers)") })
                crashes.forEach { c -> FilterChip(s.crash == c.file, { s.crash = c.file; s.ready = null }, { Text(c.title) }) }
            }
        }
        if (fromCrashOffer && s.crash != null) Text("Le rapport du dernier plantage est joint.", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().clickable { choose(clean = !s.clean) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Nettoyer les données personnelles")
                Text(
                    if (s.clean) "Adresses IP, noms de fichiers et de torrents, empreintes, pseudos, amis, messages et dossiers sont remplacés par des repères."
                    else "Fichier complet, à n'envoyer qu'au mainteneur : seuls les secrets et les trackers privés sont masqués.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(s.clean, { choose(clean = it) })
        }
        Row(Modifier.fillMaxWidth().clickable { choose(gzip = !s.gzip) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Compresser le fichier (.gz)")
                Text("Beaucoup plus petit quand le journal complet est coché", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.gzip, { choose(gzip = it) })
        }

        val r = s.ready
        if (r == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ prepare() }, enabled = !s.busy && s.parts.isNotEmpty()) { Text(if (s.busy) "Préparation…" else "Préparer le fichier") }
                if (s.parts.isEmpty()) Text("Coche au moins une partie.", Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall)
            }
        } else {
            Text("Fichier prêt : ${r.name}, ${size(r.result.bytes)}${if (r.gzip) " avant compression" else ""}. Touche une partie pour la lire ; décoche ce que tu ne veux pas envoyer.",
                Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
            r.result.parts.forEachIndexed { i, w ->
                Row(Modifier.fillMaxWidth().clickable { openPart = if (openPart == i) -1 else i }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(true, { choose(parts = s.parts - w.part); if (s.parts.isNotEmpty()) prepare() })
                    Text("${w.part.title} (${size(w.bytes)})", Modifier.weight(1f))
                    Text(if (openPart == i) "Masquer" else "Lire", color = MaterialTheme.colorScheme.primary)
                }
                if (openPart == i) SelectionContainer {
                    Text(w.head + if (w.head.length >= DiagnosticFile.HEAD_CHARS) "\n…" else "", Modifier.padding(start = 12.dp, bottom = 8.dp),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    scope.launch {
                        val done = runCatching { withContext(Dispatchers.IO) { export.saveToDownloads(r) } }
                        if (done.getOrNull() == null && done.isSuccess) pick(r) else saved(done.map { it!! })
                    }
                }, enabled = !s.busy) { Text("Enregistrer dans Téléchargements") }
                OutlinedButton({ pick(r) }, enabled = !s.busy) { Text("Choisir où enregistrer…") }
                OutlinedButton({
                    scope.launch {
                        runCatching { withContext(Dispatchers.IO) { export.outgoing(r) } }
                            .onSuccess { f -> runCatching { DiagnosticExport.share(ctx, f, r.mime, "Diagnostic Partage P2P") }; Journal.action("diagnostic partagé"); handled() }
                            .onFailure { s.message = "Partage impossible : ${it.message}" }
                    }
                }, enabled = !s.busy) { Text("Partager") }
                val publicOk = s.parts.any { it in DiagnosticFile.PUBLIC_PARTS }
                if (bug.relayAvailable()) OutlinedButton({
                    s.busy = true
                    scope.launch {
                        val parts = withContext(Dispatchers.IO) { runCatching { export.publicParts(choice()) }.getOrDefault(emptyList()) }
                        s.message = bug.send(parts).fold(
                            { a -> handled(); if (a.duplicate) "Envoyé : ce bug était déjà connu, ton rapport a été ajouté au ticket ${a.number}. Merci." else "Envoyé : ticket ${a.number}. Merci." },
                            { "Envoi impossible : ${it.message}. Tu peux ouvrir le ticket toi-même ou partager le fichier." },
                        )
                        s.busy = false
                    }
                }, enabled = !s.busy && publicOk) { Text("Envoyer") }
                OutlinedButton({
                    scope.launch {
                        val parts = withContext(Dispatchers.IO) { runCatching { export.publicParts(choice()) }.getOrDefault(emptyList()) }
                        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, bug.githubIssueUri(parts))) }
                        handled()
                    }
                }, enabled = !s.busy && publicOk) { Text("Ticket GitHub") }
                TextButton({ s.ready = null; s.saved = null; s.message = null }) { Text("Modifier") }
            }
            Text(
                (if (bug.relayAvailable()) "« Envoyer » transmet à un relais qui crée un ticket public sur le projet et ne garde rien. " else "") +
                    "« Ticket GitHub » ouvre la page du projet avec le rapport pré-rempli (compte GitHub nécessaire). Ces deux-là sont publics : " +
                    "ils n'emportent que les parties courtes (description, plantage, état, anomalies, durées, gestes, dernières lignes), toujours nettoyées. " +
                    "« Enregistrer » et « Partager » gardent tout ce que tu as coché.",
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        s.message?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary) }
        s.saved?.let { sv ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ runCatching { DiagnosticExport.open(ctx, sv.uri, s.ready?.mime ?: "text/plain") }.onFailure { s.message = "Aucune appli pour ouvrir ce fichier." } }) { Text("Ouvrir") }
                TextButton({ runCatching { DiagnosticExport.shareUri(ctx, sv.uri, s.ready?.mime ?: "text/plain") } }) { Text("Partager ce fichier") }
            }
        }
    }
}

private fun size(b: Long) = if (b < 1024 * 1024) "${b / 1024 + 1} Kio" else "%.1f Mio".format(b / 1048576.0)

/** « Plantages » (JD-22, JD-23): the reports, read off the main thread; each can be read, shared, saved or reported. */
private fun LazyListScope.crashItems(vm: MainViewModel, rows: List<CrashRow>?, reload: () -> Unit, report: (CrashRow) -> Unit) {
    item(key = "crashes-top") {
        val ctx = LocalContext.current
        val scope = rememberCoroutineScope()
        var confirm by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { withContext(Dispatchers.IO) { vm.crashes.markSeen() } }
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                when {
                    rows == null -> "Lecture des rapports…"
                    rows.isEmpty() -> "Aucun plantage enregistré."
                    else -> "Touchez un rapport pour le lire, le partager, l'enregistrer ou le signaler."
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!rows.isNullOrEmpty()) Row {
                TextButton({
                    scope.launch {
                        val text = withContext(Dispatchers.IO) { rows.joinToString("\n\n==========\n\n") { it.file.readText() } }
                        runCatching { fr.lillite.partage.Diagnostic.shareText(ctx, text, "rapports-plantage.txt", "Rapport de plantage Partage P2P") }
                    }
                }) { Text("Tout partager") }
                TextButton({ confirm = true }) { Text("Effacer", color = MaterialTheme.colorScheme.error) }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Effacer les rapports de plantage ?") },
            text = { Text("Les ${rows?.size ?: 0} rapports seront supprimés du téléphone.") },
            confirmButton = { TextButton({ confirm = false; scope.launch { withContext(Dispatchers.IO) { vm.crashes.clear() }; reload() } }) { Text("Effacer") } },
            dismissButton = { TextButton({ confirm = false }) { Text("Annuler") } },
        )
    }
    rows?.forEach { row ->
        item(key = "crash-" + row.file.name) { CrashRowItem(row, report) }
    }
}

@Composable
private fun CrashRowItem(row: CrashRow, report: (CrashRow) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            message = runCatching {
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri, "wt")?.use { o -> row.file.inputStream().use { it.copyTo(o) } } ?: error("écriture refusée") }
            }.fold({ Journal.action("rapport de plantage enregistré"); "Rapport enregistré." }, { "Enregistrement impossible : ${it.message}" })
        }
    }
    Column(Modifier.fillMaxWidth().clickable { scope.launch { text = withContext(Dispatchers.IO) { runCatching { row.file.readText() }.getOrDefault("") } } }.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(row.title, style = MaterialTheme.typography.titleSmall)
        if (row.summary.isNotBlank()) Text(row.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
    }
    text?.let { t ->
        AlertDialog(
            onDismissRequest = { text = null },
            title = { Text(row.file.name) },
            text = { SelectionContainer { Text(t.take(20_000), Modifier.verticalScroll(rememberScrollState()), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) } },
            confirmButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ runCatching { fr.lillite.partage.Diagnostic.shareText(ctx, t, row.file.name, "Rapport de plantage Partage P2P") } }) { Text("Partager") }
                    TextButton({ text = null; runCatching { save.launch(row.file.name) } }) { Text("Enregistrer") }
                    TextButton({ text = null; report(row) }) { Text("Signaler ce plantage") }
                    TextButton({ text = null }) { Text("Fermer") }
                }
            },
        )
    }
}

/** « Santé de l'appli » (JD-24): the same cards, counters and durations as before. */
private fun LazyListScope.healthItems(anomalies: List<Journal.Anomaly>, report: () -> Unit) {
    healthContent(anomalies, report)
}

/** « Journal en direct » (JD-25): detailed log, filters, detail of a line, clearing. */
private fun LazyListScope.journalItems(
    vm: MainViewModel,
    lines: List<String>,
    filtered: List<Journal.Event>?,
    setFiltered: (List<Journal.Event>?) -> Unit,
    showDetail: (Journal.Event) -> Unit,
    cleared: () -> Unit,
    createAll: () -> Unit,
) {
    item(key = "journal-top") {
        val settings by vm.settings.collectAsState()
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                "L'appli note tout ce qu'elle fait : démarrage des réseaux, connexions, recherches source par source, " +
                    "ajouts et changements d'état des transferts, réglages modifiés, erreurs et plantages. " +
                    "Les mots de passe et clés sont masqués. Le fichier de diagnostic (en haut) réunit le journal, l'état des réseaux, " +
                    "les réglages, les rapports de plantage et le journal Android de l'appli.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Journal détaillé")
                    Text("Ajoute chaque alerte libtorrent et eMule et chaque requête des moteurs de recherche", style = MaterialTheme.typography.bodySmall)
                }
                Switch(settings.detailedLog, { v -> vm.update { it.copy(detailedLog = v) } })
            }
            Row {
                Button(createAll) { Text("Créer le fichier de diagnostic") }
                TextButton({ Journal.clear(); cleared() }) { Text("Effacer") }
            }
        }
        JournalFilters(setFiltered)
        HorizontalDivider()
    }
    if (filtered != null) items(filtered.size) { i ->
        val e = filtered[i]
        Text(
            e.text(), Modifier.fillMaxWidth().clickable { showDetail(e) }.padding(horizontal = 8.dp, vertical = 2.dp),
            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            color = when {
                e.level >= Journal.Level.ERROR -> MaterialTheme.colorScheme.error
                e.level == Journal.Level.WARN -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    } else items(lines.size) { i ->
        val l = lines[i]
        Text(
            l, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
            color = when (l.getOrNull(19)) {
                'E' -> MaterialTheme.colorScheme.error
                'W' -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.onSurface
            },
        )
    }
}

/** The full-screen window of the same « Créer le fichier » (after a crash, JD-26). */
@Composable
fun DiagnosticDialog(vm: MainViewModel, crash: File?, close: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val state = remember { ComposerState(Preset.BUG.parts, clean = true, gzip = settings.diagnosticGzip, crash = crash) }
    var crashes by remember { mutableStateOf<List<CrashRow>>(emptyList()) }
    LaunchedEffect(Unit) { crashes = withContext(Dispatchers.IO) { crashRows(vm) }; Journal.action("signaler un bug" + if (crash != null) " (après un plantage)" else "") }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Card(Modifier.fillMaxSize().padding(8.dp)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                Text("Signaler un bug", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
                DiagnosticComposer(vm, state, crashes, fromCrashOffer = crash != null)
                TextButton(close, Modifier.padding(horizontal = 8.dp)) { Text("Fermer") }
            }
        }
    }
}

/** Summary of the single entry in Réglages (JD-1), with the crash reports not read yet. */
fun diagnosticSummary(unseen: Int): String =
    (if (unseen > 0) "$unseen plantage${if (unseen > 1) "s" else ""} pas encore lu${if (unseen > 1) "s" else ""} · " else "") +
        "Journal de l'appli, rapports de plantage, santé de l'appli et signalement de bug, en un seul endroit ; " +
        "un fichier au contenu choisi, à enregistrer sur le téléphone ou à partager"

/** Words that lead to the single page from the settings search and the universal search (JD-3). */
private val DIAGNOSTIC_WORDS = listOf(
    "journal", "journaux", "logs", "logcat", "plantage", "plantages", "plante", "crash", "crashs", "crashes", "diagnostic", "diagnostics",
    "bug", "bugs", "bogue", "sante", "anomalie", "anomalies", "rapport", "rapports", "trace", "traces", "erreur", "erreurs", "signaler",
)

fun diagnosticMatches(query: String): Boolean {
    val q = java.text.Normalizer.normalize(query.trim().lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    if (q.length < 3) return false
    return q.split(Regex("[^a-z0-9]+")).any { w -> w.length >= 3 && DIAGNOSTIC_WORDS.any { it.startsWith(w) } }
}
