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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.DiagnosticFile
import fr.lillite.partage.core.DiagnosticFile.Part
import fr.lillite.partage.core.DiagnosticFile.Preset
import fr.lillite.partage.core.DiagnosticPeriod.Kind
import fr.lillite.partage.core.Journal
import fr.lillite.partage.diag.BugReport
import fr.lillite.partage.diag.DiagnosticExport
import fr.lillite.partage.diag.DiagnosticJob
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Title of the single page, in Réglages and in its own header (JD-1). */
const val DIAGNOSTIC_TITLE = "Journal, plantages et rapports"

/** The four parts of the page, in order (JD-4). */
enum class HubPart(val label: String) { CREATE("Créer le fichier"), CRASHES("Plantages"), HEALTH("Santé de l'appli"), JOURNAL("Journal en direct") }

/** Lot L3: [HubPart.label] in the app's language (the enum keeps its French, read by the tests and the search). */
val HubPart.shownLabel: String
    get() = appText(
        when (this) {
            HubPart.CREATE -> R.string.diag_diagnostichub_creer_fichier
            HubPart.CRASHES -> R.string.diag_diagnostichub_plantages
            HubPart.HEALTH -> R.string.diag_diagnostichub_sante_appli
            HubPart.JOURNAL -> R.string.diag_diagnostichub_journal_direct
        },
    )

/** Old pages of Réglages and where they land on the single page (JD-2). */
fun hubFocus(page: String): HubPart = when (page) {
    "crashes" -> HubPart.CRASHES
    "health" -> HubPart.HEALTH
    "journal" -> HubPart.JOURNAL
    else -> HubPart.CREATE
}

/** One crash report as the list shows it, read off the main thread (JD-22). */
data class CrashRow(val file: File, val title: String, val summary: String)

/**
 * The choices of the file (JD-6 to JD-12), kept for the whole page: the parts of Santé and
 * Plantages set them (« Signaler un bug », « Signaler ce plantage ») and the part « Créer le
 * fichier » shows them.
 */
@Suppress("LongParameterList") // the choices of the page, one by one
class ComposerState(
    parts: Set<Part>,
    clean: Boolean,
    gzip: Boolean,
    crash: File? = null,
    span: DiagnosticExport.Span = DiagnosticExport.Span(),
    split: Long = DiagnosticFile.SPLIT_DEFAULT,
) {
    var parts by mutableStateOf(parts)
    var clean by mutableStateOf(clean)
    var gzip by mutableStateOf(gzip)
    var span by mutableStateOf(span)
    var split by mutableStateOf(split)
    var description by mutableStateOf("")

    /** null = every crash report (the last 10). */
    var crash by mutableStateOf(crash)
    var ready by mutableStateOf<DiagnosticExport.Ready?>(null)
    var saved by mutableStateOf<DiagnosticExport.Saved?>(null)
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)

    /** Takes a preset; a bug report covers the last 24 hours, « Tout » the whole journal (JD-41). */
    fun preset(p: Preset) {
        parts = p.parts
        span = spanFor(p)
        ready = null
    }

    fun spanFor(p: Preset): DiagnosticExport.Span = when (p) {
        Preset.BUG -> DiagnosticExport.Span(Kind.DAY)
        Preset.ALL -> DiagnosticExport.Span()
        else -> span
    }

    companion object {
        /** The choices and the text typed survive a rotation (the file itself is prepared again). */
        val Saver = listSaver<ComposerState, Any>(
            save = { listOf(it.parts.joinToString(",") { p -> p.id }, it.clean, it.gzip, it.description, it.crash?.path ?: "", it.span.kind.id, it.span.from, it.span.to, it.split) },
            restore = { v ->
                ComposerState(
                    Part.parse((v[0] as String).split(',').filter { it.isNotEmpty() }), v[1] as Boolean, v[2] as Boolean,
                    (v[4] as String).takeIf { it.isNotEmpty() }?.let(::File),
                    // a state kept by an older version has no period
                    DiagnosticExport.Span(Kind.entries.firstOrNull { it.id == v.getOrNull(5) } ?: Kind.ALL, v.getOrNull(6) as? Long ?: 0, v.getOrNull(7) as? Long ?: 0),
                    v.getOrNull(8) as? Long ?: DiagnosticFile.SPLIT_DEFAULT,
                ).also { it.description = v[3] as String }
            },
        )
    }
}

/**
 * « Journal, plantages et rapports » (cahier JD): what were four pages (Journal et diagnostic,
 * Rapports de plantage, Santé de l'appli, Signaler un bug) on one page that scrolls, with
 * shortcuts to each part and nothing left out.
 */
@Composable
fun DiagnosticHubScreen(vm: MainViewModel, start: String) {
    val settings by vm.settings.collectAsState()
    val state = rememberSaveable(saver = ComposerState.Saver) {
        ComposerState(
            DiagnosticFile.Part.parse(settings.diagnosticParts), settings.diagnosticClean, settings.diagnosticGzip,
            span = DiagnosticExport.Span(Kind.remembered(settings.diagnosticPeriod)), split = DiagnosticFile.splitOf(settings.diagnosticSplit),
        ).also {
            if (start == "bug") it.preset(Preset.BUG)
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

    /** While a file is being made its choices are kept: a report asked from below is not taken, and the page says so. */
    fun free(): Boolean = !DiagnosticJob.state.value.running.also { if (it) state.message = appText(R.string.diag_periode_fichier_en_cours) }
    // once the crash reports are read: their number moves the parts below them
    LaunchedEffect(crashes != null) { if (crashes != null) hubFocus(start).takeIf { it != HubPart.CREATE }?.let { go(it) } }

    Column(Modifier.fillMaxSize().testTag("diagnostic")) {
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            HubPart.entries.forEach { p ->
                val n = when (p) { HubPart.CRASHES -> crashes?.size ?: 0; HubPart.HEALTH -> anomalies.size; else -> 0 }
                FilterChip(false, { go(p) }, { Text(p.shownLabel + if (n > 0) " ($n)" else "") })
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = list) {
            hubHeader(HubPart.CREATE, open) { open = it }
            if (HubPart.CREATE.name in open) item(key = "composer") { DiagnosticComposer(vm, state, crashes.orEmpty(), fromCrashOffer = false) }

            hubHeader(HubPart.CRASHES, open) { open = it }
            if (HubPart.CRASHES.name in open) crashItems(vm, crashes, { reload++ }) { row ->
                if (free()) { state.preset(Preset.BUG); state.crash = row.file }
                go(HubPart.CREATE)
            }

            hubHeader(HubPart.HEALTH, open) { open = it }
            if (HubPart.HEALTH.name in open) healthContent(anomalies) {
                if (free()) { state.preset(Preset.BUG); state.crash = null }
                go(HubPart.CREATE)
            }
            // LC-18: write speed of the download folders (BitTorrent, incomplete folder)
            if (HubPart.HEALTH.name in open) {
                item(key = "health-write") {
                    Column(Modifier.padding(16.dp)) {
                        Text(appText(R.string.diag_diagnostichub_vitesse_ecriture_dossiers), style = MaterialTheme.typography.labelLarge)
                        WriteTest(vm, listOf(vm.btFolderPath(), vm.btSettings().organize.incompleteFolder).filter { it.isNotBlank() }.distinct())
                    }
                }
            }

            hubHeader(HubPart.JOURNAL, open) { open = it }
            if (HubPart.JOURNAL.name in open) journalItems(vm, lines, filtered, { filtered = it }, { detail = it }, { lines = emptyList() }) {
                if (free()) state.preset(Preset.ALL)
                go(HubPart.CREATE)
            }
        }
    }
}

/** Header of a part, touched to fold or unfold it (JD-5). */
private fun LazyListScope.hubHeader(p: HubPart, open: Set<String>, set: (Set<String>) -> Unit) {
    item(key = "h-" + p.name) {
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().clickable { set(if (p.name in open) open - p.name else open + p.name) }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(p.shownLabel, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Text(if (p.name in open) appText(R.string.diag_diagnostichub_replier) else appText(R.string.diag_diagnostichub_deplier), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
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

    fun choice() = DiagnosticExport.Choice(s.parts, s.clean, s.gzip, s.description, s.crash, s.span, s.split)
    fun choose(parts: Set<Part> = s.parts, clean: Boolean = s.clean, gzip: Boolean = s.gzip, span: DiagnosticExport.Span = s.span, split: Long = s.split) {
        s.parts = parts; s.clean = clean; s.gzip = gzip; s.span = span; s.split = split; s.ready = null; s.saved = null
        if (!fromCrashOffer) vm.updateUiOnly { it.copy(diagnosticParts = parts.sortedBy { p -> p.ordinal }.mapTo(LinkedHashSet()) { p -> p.id },
            diagnosticClean = clean, diagnosticGzip = gzip, diagnosticPeriod = Kind.remembered(span.kind.id).id, diagnosticSplit = split,
        ) }
    }
    // JD-33: the file is made by the app, not by this page: leaving it or turning the phone does
    // not stop it, and the page takes the file back when it is ready for the choice shown
    val job by DiagnosticJob.state.collectAsState()
    val preparing = job.running
    // the choices of the file under way or just made are those shown, even after the page was
    // left (its typed text and picked crash are gone then) or for a file asked elsewhere
    LaunchedEffect(job.choice, job.running) {
        val c = job.choice ?: return@LaunchedEffect
        if (c != choice()) {
            s.parts = c.parts
            s.clean = c.clean
            s.gzip = c.gzip
            s.description = c.description
            s.crash = c.crash
            s.span = c.span
            s.split = c.split
        }
    }
    LaunchedEffect(job.running, job.ready, job.error) {
        if (job.running || job.choice == null) return@LaunchedEffect
        job.ready?.let { r -> if (r.files.all { it.isFile }) s.ready = r }
        job.error?.let { e -> if (e !is java.util.concurrent.CancellationException) s.message = appText(R.string.diag_diagnostichub_fichier_impossible_creer, e.message ?: e.javaClass.simpleName) }
        DiagnosticJob.taken(job.choice)
    }
    fun prepare() {
        s.message = null
        s.ready = null
        vm.prepareDiagnostic(choice())
    }
    fun handled() { if (fromCrashOffer) vm.crashes.reportHandled() }
    fun saved(r: Result<DiagnosticExport.Saved>) {
        r.onSuccess {
            val n = it.uris.size
            s.saved = it
            s.message = if (n == 1) appText(R.string.diag_diagnostichub_enregistre, it.where) else appPlural(R.plurals.diag_morceaux_enregistres, n, n, it.where)
            handled()
        }
            .onFailure { s.message = appText(R.string.diag_diagnostichub_enregistrement_impossible, it.message ?: it.javaClass.simpleName) }
    }
    val pickPlain = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val r = s.ready; if (uri != null && r != null) scope.launch { saved(runCatching { withContext(Dispatchers.IO) { export.saveTo(r, uri) } }) }
    }
    val pickGz = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        val r = s.ready; if (uri != null && r != null) scope.launch { saved(runCatching { withContext(Dispatchers.IO) { export.saveTo(r, uri) } }) }
    }
    // JD-46: several pieces go to a folder, picked the same way
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val r = s.ready; if (uri != null && r != null) scope.launch { saved(runCatching { withContext(Dispatchers.IO) { export.saveToFolder(r, uri) } }) }
    }
    var pendingPublic by remember { mutableStateOf<Pair<Boolean, List<BugReport.Part>>?>(null) }
    fun askPublic(relay: Boolean) {
        s.busy = true; s.message = null
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { export.publicParts(choice()) } }
                .onSuccess { if (it.isEmpty()) { s.message = appText(R.string.diag_diagnostichub_rien_envoyer_coche) } else { pendingPublic = relay to it } }
                .onFailure { s.message = appText(R.string.diag_diagnostichub_rapport_impossible_preparer, it.message ?: it.javaClass.simpleName) }
            s.busy = false
        }
    }
    pendingPublic?.let { (relay, parts) ->
        PublicPreviewDialog(bug, parts, relay, close = { pendingPublic = null }) { chosen ->
            pendingPublic = null
            if (relay) {
                s.busy = true
                scope.launch {
                    s.message = bug.send(chosen).fold(
                        { a -> handled(); if (a.duplicate) appText(R.string.diag_diagnostichub_envoye_bug_etait, a.number) else appText(R.string.diag_diagnostichub_envoye_ticket_merci, a.number) },
                        { appText(R.string.diag_diagnostichub_envoi_impossible_peux, it.message) },
                    )
                    s.busy = false
                }
            } else {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, bug.githubIssueUri(chosen))) }
                handled()
            }
        }
    }
    fun pick(r: DiagnosticExport.Ready) = runCatching { if (r.files.size > 1) pickFolder.launch(null) else if (r.gzip) pickGz.launch(r.name) else pickPlain.launch(r.name) }
        .onFailure { s.message = appText(R.string.diag_diagnostichub_selecteur_fichiers_android) }

    /** The file, all its pieces or the one chosen, through the share menu (JD-18, JD-46). */
    suspend fun shareOut(r: DiagnosticExport.Ready, files: List<File>) {
        runCatching { withContext(Dispatchers.IO) { export.outgoing(r) } }
            .onSuccess {
                runCatching { DiagnosticExport.shareUris(ctx, files.map { DiagnosticExport.uriOf(ctx, it) }, r.mime, appText(R.string.diag_diagnostichub_partage_titre)) }
                Journal.action("diagnostic partagé")
                handled()
            }
            .onFailure { s.message = appText(R.string.diag_diagnostichub_partage_impossible, it.message) }
    }

    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("composer")) {
        Text(
            appText(R.string.diag_diagnostichub_coche_fichier_doit),
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val current = Preset.of(s.parts)
            Preset.entries.forEach { p -> FilterChip(current == p, { choose(parts = p.parts, span = s.spanFor(p)) }, { Text(p.label) }, enabled = !preparing) }
        }
        Part.entries.forEach { p ->
            Row(
                Modifier.fillMaxWidth().toggleable(p in s.parts, enabled = !preparing, role = Role.Checkbox, onValueChange = { v -> choose(parts = if (v) s.parts + p else s.parts - p) }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(p in s.parts, null, enabled = !preparing)
                Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                    Text(p.title)
                    Text(p.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (p == Part.DESCRIPTION && p in s.parts) OutlinedTextField(
                s.description, { s.description = it; s.ready = null }, Modifier.fillMaxWidth().heightIn(min = 100.dp).padding(start = 12.dp),
                enabled = !preparing,
                label = { Text(appText(R.string.diag_diagnostichub_passe_facultatif)) },
            )
            if (p == Part.CRASHES && p in s.parts && crashes.isNotEmpty()) FlowRow(Modifier.padding(start = 48.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                fun pickCrash(f: File?) {
                    s.crash = f
                    s.ready = null
                }
                FilterChip(s.crash == null, { pickCrash(null) }, { Text(appText(R.string.diag_diagnostichub_tous_derniers)) }, enabled = !preparing)
                crashes.forEach { c -> FilterChip(s.crash == c.file, { pickCrash(c.file) }, { Text(c.title) }, enabled = !preparing) }
            }
        }
        PeriodRow(s.span, enabled = !preparing) { choose(span = it) }
        if (fromCrashOffer && s.crash != null) Text(appText(R.string.diag_diagnostichub_rapport_dernier_plantage), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().toggleable(s.clean, enabled = !preparing, role = Role.Switch, onValueChange = { choose(clean = it) }).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.diag_diagnostichub_nettoyer_donnees_personnelles))
                Text(
                    if (s.clean) appText(R.string.diag_diagnostichub_adresses_noms_fichiers)
                    else appText(R.string.diag_diagnostichub_fichier_complet_envoyer),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(s.clean, null, enabled = !preparing)
        }
        Row(Modifier.fillMaxWidth().toggleable(s.gzip, enabled = !preparing, role = Role.Switch, onValueChange = { choose(gzip = it) }).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.diag_diagnostichub_compresser_fichier))
                Text(appText(R.string.diag_diagnostichub_beaucoup_plus_petit), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.gzip, null, enabled = !preparing)
        }
        SplitRow(s.split, enabled = !preparing) { choose(split = it) }

        val r = s.ready
        if (r == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ prepare() }, enabled = !s.busy && !preparing && s.parts.isNotEmpty() && s.span.valid()) {
                    Text(if (preparing) appText(R.string.diag_diagnostichub_preparation) else appText(R.string.diag_diagnostichub_preparer_fichier))
                }
                if (s.parts.isEmpty()) Text(appText(R.string.diag_diagnostichub_coche_moins_partie), Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodySmall)
            }
            if (preparing) PreparingProgress(job)
        } else {
            Text(appText(R.string.diag_diagnostichub_fichier_pret_touche, r.name, size(r.result.bytes), if (r.gzip) appText(R.string.diag_diagnostichub_avant_compression) else ""),
                Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium,
            )
            if (r.empty) EmptyPeriod {
                choose(span = DiagnosticExport.Span())
                prepare()
            }
            if (r.files.size > 1) PiecesList(r) { f -> scope.launch { shareOut(r, listOf(f)) } }
            r.result.parts.forEachIndexed { i, w ->
                Row(Modifier.fillMaxWidth().clickable { openPart = if (openPart == i) -1 else i }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(true, { choose(parts = s.parts - w.part)
                        if (s.parts.isNotEmpty()) prepare() }, Modifier.named(w.part.title))
                    Text("${w.part.title} (${size(w.bytes)})", Modifier.weight(1f))
                    Text(if (openPart == i) appText(R.string.diag_diagnostichub_masquer) else appText(R.string.diag_diagnostichub_lire), color = MaterialTheme.colorScheme.primary)
                }
                if (openPart == i) SelectionContainer {
                    Text(
                        w.head + if (w.head.length >= DiagnosticFile.HEAD_CHARS) "\n…" else "", Modifier.padding(start = 12.dp, bottom = 8.dp),
                        fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({
                    scope.launch {
                        val done = runCatching { withContext(Dispatchers.IO) { export.saveToDownloads(r) } }
                        if (done.getOrNull() == null && done.isSuccess) pick(r) else saved(done.map { it!! })
                    }
                }, enabled = !s.busy) { Text(appText(R.string.diag_diagnostichub_enregistrer_telechargements)) }
                OutlinedButton({ pick(r) }, enabled = !s.busy) { Text(appText(R.string.diag_diagnostichub_choisir_enregistrer)) }
                OutlinedButton({
                    scope.launch { shareOut(r, r.files) }
                }, enabled = !s.busy) { Text(appText(R.string.diag_diagnostichub_partager)) }
                val publicOk = s.parts.any { it in DiagnosticFile.PUBLIC_PARTS }
                // JD-19: what goes public is shown exactly, before anything leaves (JR-52)
                if (bug.relayAvailable()) OutlinedButton({ askPublic(true) }, enabled = !s.busy && publicOk) { Text(appText(R.string.diag_diagnostichub_envoyer)) }
                OutlinedButton({ askPublic(false) }, enabled = !s.busy && publicOk) { Text(appText(R.string.diag_diagnostichub_ticket_github)) }
                TextButton({ s.ready = null; s.saved = null; s.message = null }) { Text(appText(R.string.diag_diagnostichub_modifier)) }
            }
            Text(
                (if (bug.relayAvailable()) appText(R.string.diag_diagnostichub_envoyer_transmet_relais) else "") +
                    appText(R.string.diag_diagnostichub_ticket_github_ouvre),
                Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
            )
        }
        s.message?.let { Text(it, Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary) }
        s.saved?.let { sv ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // several pieces: each one opens from the list above
                if (sv.uris.size == 1) TextButton({
                    runCatching { DiagnosticExport.open(ctx, sv.uri, s.ready?.mime ?: "text/plain") }.onFailure { s.message = appText(R.string.diag_diagnostichub_aucune_appli_ouvrir) }
                }) { Text(appText(R.string.diag_diagnostichub_ouvrir)) }
                TextButton({ runCatching { DiagnosticExport.shareUris(ctx, sv.uris, s.ready?.mime ?: "text/plain", appText(R.string.diag_diagnostichub_partage_titre)) } }) {
                    Text(if (sv.uris.size == 1) appText(R.string.diag_diagnostichub_partager_fichier) else appText(R.string.diag_morceaux_partager_tous))
                }
            }
        }
    }
}

/**
 * Where the file under way is (JD-33): the part being written and, for the journal of several
 * days, how much of it is read; the work goes on if the page is left.
 */
@Composable
private fun PreparingProgress(job: DiagnosticJob.State) {
    val journal = job.part == Part.JOURNAL && job.total > 0
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        if (journal) {
            val f = (job.done.toFloat() / job.total).coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { f }, Modifier.fillMaxWidth())
            Text(
                appText(R.string.diag_diagnostichub_avancement_journal, (f * 100).toInt(), size(job.done), size(job.total)),
                Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            job.part?.let { Text(appText(R.string.diag_diagnostichub_avancement_partie, it.title), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall) }
        }
        Text(appText(R.string.diag_diagnostichub_continue_page_quittee), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun size(b: Long) = if (b < 1024 * 1024) appText(R.string.diag_diagnostichub_kio, b / 1024 + 1) else appText(R.string.diag_diagnostichub_mio, "%.1f".format(b / 1048576.0))

/** « Journal en direct » (JD-25): detailed log, filters, detail of a line, clearing. */
@Suppress("LongParameterList") // the page's state and its callbacks, like a Composable's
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
        val scope = rememberCoroutineScope()
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text(
                appText(R.string.diag_diagnostichub_appli_note_tout),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.fillMaxWidth().switchRow(settings.detailedLog) { v -> vm.update { it.copy(detailedLog = v) } }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(appText(R.string.diag_diagnostichub_journal_detaille))
                    Text(appText(R.string.diag_diagnostichub_ajoute_chaque_alerte), style = MaterialTheme.typography.bodySmall)
                }
                Switch(settings.detailedLog, null, RowControl)
            }
            Row {
                Button(createAll) { Text(appText(R.string.diag_diagnostichub_creer_fichier_diagnostic)) }
                TextButton({ scope.launch { withContext(Dispatchers.IO) { Journal.clear() }; cleared() } }) { Text(appText(R.string.diag_diagnostichub_effacer_journal)) }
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

/**
 * Exactly what « Envoyer » or « Ticket GitHub » makes public (JD-19, JR-52): each part, its size,
 * readable, and the parts can still be left out. Nothing leaves before the button is pressed.
 */
@Composable
private fun PublicPreviewDialog(bug: BugReport, parts: List<BugReport.Part>, relay: Boolean, close: () -> Unit, confirm: (List<BugReport.Part>) -> Unit) {
    var list by remember { mutableStateOf(parts) }
    var open by remember { mutableIntStateOf(-1) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (relay) appText(R.string.diag_diagnostichub_envoyer_rapport) else appText(R.string.diag_diagnostichub_ouvrir_ticket_rapport)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(appText(R.string.diag_diagnostichub_voici_exactement_sera, bug.text(list).toByteArray().size / 1024),
                    style = MaterialTheme.typography.bodyMedium,
                )
                list.forEachIndexed { i, part ->
                    Row(Modifier.fillMaxWidth().clickable { open = if (open == i) -1 else i }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(part.included, { v -> list = list.toMutableList().also { it[i] = part.copy(included = v) } }, Modifier.named(part.title))
                        Text(appText(R.string.diag_diagnostichub_kio2, part.title, part.text.length / 1024 + 1), Modifier.weight(1f))
                        Text(if (open == i) appText(R.string.diag_diagnostichub_masquer) else appText(R.string.diag_diagnostichub_lire), color = MaterialTheme.colorScheme.primary)
                    }
                    if (open == i) SelectionContainer {
                        Text(
                            part.text.take(20_000) + if (part.text.length > 20_000) "\n…" else "", Modifier.padding(start = 12.dp, bottom = 8.dp),
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton({ confirm(list) }, enabled = list.any { it.included }) { Text(if (relay) appText(R.string.diag_diagnostichub_envoyer) else appText(R.string.diag_diagnostichub_ouvrir_ticket)) } },
        dismissButton = { TextButton(close) { Text(appText(R.string.diag_diagnostichub_annuler)) } },
    )
}

/** The full-screen window of the same « Créer le fichier » (after a crash, JD-26). */
@Composable
fun DiagnosticDialog(vm: MainViewModel, crash: File?, close: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val state = remember { ComposerState(Preset.BUG.parts, clean = true, gzip = settings.diagnosticGzip, crash = crash, span = DiagnosticExport.Span(Kind.DAY), split = DiagnosticFile.splitOf(settings.diagnosticSplit)) }
    var crashes by remember { mutableStateOf<List<CrashRow>>(emptyList()) }
    LaunchedEffect(Unit) { crashes = withContext(Dispatchers.IO) { crashRows(vm) }; Journal.action("signaler un bug" + if (crash != null) " (après un plantage)" else "") }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Card(Modifier.fillMaxSize().padding(8.dp)) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                Text(appText(R.string.diag_diagnostichub_signaler_bug), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
                DiagnosticComposer(vm, state, crashes, fromCrashOffer = crash != null)
                TextButton(close, Modifier.padding(horizontal = 8.dp)) { Text(appText(R.string.diag_diagnostichub_fermer)) }
            }
        }
    }
}

/** Summary of the single entry in Réglages (JD-1), with the crash reports not read yet. */
fun diagnosticSummary(unseen: Int): String =
    (if (unseen > 0) appText(R.string.diag_diagnostichub_plantage_encore, unseen, if (unseen > 1) "s" else "") else "") +
        appText(R.string.diag_diagnostichub_journal_appli_rapports)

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
