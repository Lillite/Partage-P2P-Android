@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package fr.lillite.partage.ui

import android.content.Intent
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
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Journal
import fr.lillite.partage.diag.BugReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What each anomaly means, in simple words, and what the user can do (JR-46). */
private fun advice(kind: String): String = when (kind) {
    "débit nul" -> "Des sources sont connectées mais rien n'arrive. Essaie de mettre en pause puis de reprendre. Si cela dure, signale-le : c'est peut-être un bug."
    "état figé" -> "Le transfert reste bloqué au même endroit. Une pause puis une reprise suffit souvent ; sinon, signale-le."
    "boucle de reconnexion" -> "L'appli se reconnecte sans arrêt au même endroit, ce qui use la batterie. Vérifie ta connexion ; si elle est bonne, signale-le."
    "erreurs répétées" -> "La même erreur revient très souvent. Ce n'est pas grave tout de suite, mais c'est sûrement un bug : signale-le."
    "parties corrompues" -> "Des morceaux reçus sont abîmés. Cela vient d'une source qui envoie de mauvaises données ou d'un stockage qui fatigue. L'appli les retélécharge seule."
    "DHT vide", "Kad vide" -> "L'appli ne trouve personne sur ce réseau. Vérifie que ta connexion fonctionne et que le port est ouvert (assistant de démarrage, test du port)."
    "VPN coupé" -> "Ton VPN s'est arrêté pendant un téléchargement. Relance-le si tu veux que tout passe par lui."
    "file disque saturée", "erreurs disque", "espace qui baisse vite" -> "Le stockage ne suit pas ou se remplit vite. Libère de la place ou choisis un dossier plus rapide."
    "téléphone chaud" -> "Le téléphone chauffe et Android peut le ralentir. Laisse-le refroidir ou baisse les débits."
    "mémoire qui monte", "mémoire presque pleine" -> "L'appli utilise de plus en plus de mémoire. Redémarre-la si elle ralentit, et signale-le : c'est peut-être une fuite."
    "écran figé" -> "L'écran n'a pas répondu pendant un moment. Si cela revient, signale-le avec ce que tu faisais."
    "lenteur", "démarrage lent" -> "Une opération a pris beaucoup plus de temps que d'habitude."
    "arrière-plan restreint" -> "Android empêche l'appli de travailler écran éteint. Dans les réglages Android de l'appli, choisis « Batterie : sans restriction »."
    "service sans transfert" -> "Les réseaux tournent sans rien transférer. Tu peux les arrêter pour économiser la batterie."
    else -> "Comportement inhabituel noté par l'appli. Si tu constates un problème, signale-le : ce détail y sera joint."
}

/** Recent anomalies, explained, with hourly counters and measured durations (JR-45, 46). */
@Composable
fun HealthScreen(vm: MainViewModel, report: () -> Unit) {
    val anomalies by Journal.anomalies.collectAsState()
    val fmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(16.dp)) {
                Text(
                    "L'appli surveille seule ce qui marche mal sans planter : téléchargement qui n'avance pas, reconnexions en boucle, " +
                        "erreurs répétées, écran figé, mémoire, stockage, batterie. Rien n'est envoyé sans ton accord.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(report) { Text("Signaler un bug") }
                    TextButton({ Journal.clearAnomalies() }, enabled = anomalies.isNotEmpty()) { Text("Tout effacer") }
                }
            }
            HorizontalDivider()
            if (anomalies.isEmpty()) Text("Aucune anomalie récente. Tout va bien.", Modifier.padding(16.dp))
        }
        items(anomalies.asReversed()) { a ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(a.kind.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.titleSmall)
                    Text(a.detail, style = MaterialTheme.typography.bodyMedium)
                    Text(advice(a.kind), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        (if (a.count > 1) "${a.count} fois · première le ${fmt.format(Date(a.first))} · " else "") + "dernière le ${fmt.format(Date(a.last))}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        item {
            val counters = remember(anomalies) { Journal.counters() }
            val total = counters.values.flatMap { it.entries }.groupBy({ it.key }, { it.value }).mapValues { it.value.sum() }
            if (total.isNotEmpty()) {
                Text("Sur les dernières 48 h", Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.labelLarge)
                total.entries.sortedByDescending { it.value }.forEach { (k, v) -> Text("$k : $v", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
            }
            val spans = remember(anomalies) { Journal.spans() }
            if (spans.isNotEmpty()) {
                Text("Durées mesurées", Modifier.padding(start = 16.dp, top = 16.dp), style = MaterialTheme.typography.labelLarge)
                spans.forEach { s ->
                    Text("${s.name} : ${s.count} fois, moyenne ${if (s.count > 0) s.totalMs / s.count else 0} ms, max ${s.maxMs} ms" + if (s.slow > 0) ", ${s.slow} lentes" else "",
                        Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        // LC-18: write speed of the download folders (BitTorrent, incomplete folder)
        item {
            Column(Modifier.padding(16.dp)) {
                Text("Vitesse d'écriture des dossiers de téléchargement", style = MaterialTheme.typography.labelLarge)
                WriteTest(vm, listOf(vm.btFolderPath(), vm.btSettings().organize.incompleteFolder).filter { it.isNotBlank() }.distinct())
            }
        }
    }
}

/**
 * « Signaler un bug » (JR-51, 52, 55, 59): a description, the choice to join the log, then
 * the exact cleaned report with its size and parts that can be left out, and three ways to
 * send it. Nothing leaves before the user presses one of them.
 */
@Composable
fun BugReportDialog(vm: MainViewModel, crash: File?, close: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val report = remember { vm.bugReport() }
    var description by remember { mutableStateOf("") }
    var withLog by remember { mutableStateOf(true) }
    var parts by remember { mutableStateOf<List<BugReport.Part>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableIntStateOf(-1) }
    LaunchedEffect(Unit) { Journal.action("signaler un bug" + if (crash != null) " (après un plantage)" else "") }
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Card(Modifier.fillMaxSize().padding(8.dp)) {
            Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
                Text("Signaler un bug", style = MaterialTheme.typography.titleLarge)
                val p = parts
                if (p == null) {
                    Text(
                        "Décris ce qui ne va pas si tu veux (facultatif). Le rapport est ensuite nettoyé : clés et passkeys, mots de passe, " +
                            "adresses IP, noms de fichiers et de torrents, empreintes, pseudos, amis, contenus des messages et dossiers personnels " +
                            "sont retirés. Tu verras le rapport exact avant tout envoi.",
                        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
                    )
                    if (crash != null) Text("Le rapport du dernier plantage sera joint.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text("Ce qui s'est passé (facultatif)") })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(withLog, { withLog = it })
                        Text("Joindre les dernières lignes du journal (recommandé)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({
                            busy = true
                            scope.launch {
                                parts = withContext(Dispatchers.Default) { runCatching { report.build(description, crash, withLog) }.getOrElse { listOf(BugReport.Part("erreur", "Erreur", it.toString())) } }
                                busy = false
                            }
                        }, enabled = !busy) { Text(if (busy) "Préparation…" else "Voir le rapport") }
                        TextButton(close) { Text("Annuler") }
                    }
                } else {
                    val text = report.text(p)
                    Text("Voici exactement ce qui partira (${text.toByteArray().size / 1024} Kio). Décoche ce que tu ne veux pas envoyer ; touche une partie pour la lire.",
                        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    p.forEachIndexed { i, part ->
                        Row(Modifier.fillMaxWidth().clickable { open = if (open == i) -1 else i }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(part.included, { v -> parts = p.toMutableList().also { it[i] = part.copy(included = v) } })
                            Text("${part.title} (${part.text.length / 1024 + 1} Kio)", Modifier.weight(1f))
                            Text(if (open == i) "Masquer" else "Lire", color = MaterialTheme.colorScheme.primary)
                        }
                        if (open == i) SelectionContainer {
                            Text(part.text.take(20_000) + if (part.text.length > 20_000) "\n…" else "", Modifier.padding(start = 12.dp, bottom = 8.dp),
                                fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    result?.let { Text(it, Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.primary) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (report.relayAvailable()) Button({
                            busy = true
                            scope.launch {
                                result = report.send(p).fold(
                                    { a -> crash?.let { vm.crashes.reportHandled() }; if (a.duplicate) "Envoyé : ce bug était déjà connu, ton rapport a été ajouté au ticket ${a.number}. Merci." else "Envoyé : ticket ${a.number}. Merci." },
                                    { "Envoi impossible : ${it.message}. Tu peux ouvrir le ticket toi-même ou partager le rapport." },
                                )
                                busy = false
                            }
                        }, enabled = !busy && p.any { it.included }) { Text(if (busy) "Envoi…" else "Envoyer") }
                        OutlinedButton({
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, report.githubIssueUri(p))) }
                            crash?.let { vm.crashes.reportHandled() }
                        }, enabled = p.any { it.included }) { Text("Ticket GitHub") }
                        OutlinedButton({
                            runCatching { fr.lillite.partage.Diagnostic.share(ctx, report.file(p), "Rapport de bug Partage P2P") }
                            crash?.let { vm.crashes.reportHandled() }
                        }, enabled = p.any { it.included }) { Text("Partager") }
                        TextButton({ parts = null; result = null }) { Text("Modifier") }
                        TextButton(close) { Text("Fermer") }
                    }
                    Text(
                        (if (report.relayAvailable()) "« Envoyer » transmet ce rapport, sans rien d'autre, à un relais qui crée un ticket public sur le projet et ne garde rien. " else "") +
                            "« Ticket GitHub » ouvre la page du projet avec le rapport pré-rempli (compte GitHub nécessaire). « Partager » l'envoie où tu veux.",
                        Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/** After a crash, at the next start: a discreet offer, never an automatic sending (JR-34). */
@Composable
fun CrashOfferDialog(vm: MainViewModel) {
    var shown by remember { mutableStateOf(vm.crashes.pendingReport()) }
    var report by remember { mutableStateOf(false) }
    if (shown) {
        AlertDialog(
            onDismissRequest = { shown = false; vm.crashes.reportHandled() },
            title = { Text("L'appli s'est arrêtée") },
            text = { Text("La dernière fois, l'appli s'est arrêtée à cause d'un bug. Tu peux envoyer le rapport pour qu'il soit corrigé : il est nettoyé de tout ce qui est personnel, et tu le verras avant.") },
            confirmButton = { TextButton({ shown = false; report = true }) { Text("Voir le rapport") } },
            dismissButton = { TextButton({ shown = false; vm.crashes.reportHandled() }) { Text("Non merci") } },
        )
    }
    if (report) BugReportDialog(vm, vm.crashes.list().firstOrNull()) { report = false; vm.crashes.reportHandled() }
}

/** Detail of one category for a limited time (JR-5). */
@Composable
fun DetailLevelDialog(close: () -> Unit) {
    var cat by remember { mutableStateOf(Journal.Category.APP) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Journal en détail, pour un temps") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Choisis la partie de l'appli à suivre de près. Le journal reviendra seul à la normale, pour ne pas remplir le téléphone.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Journal.Category.entries.forEach { c -> FilterChip(cat == c, { cat = c }, { Text(c.label) }) }
                }
                val active = Journal.levels()
                if (active.isNotEmpty()) {
                    val fmt = SimpleDateFormat("HH:mm", Locale.FRANCE)
                    Text("En cours : " + active.entries.joinToString { "${it.key.label} jusqu'à ${fmt.format(Date(it.value.second))}" }, Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            Row {
                listOf("15 min" to 15L, "1 h" to 60L, "6 h" to 360L).forEach { (l, m) ->
                    TextButton({ Journal.setLevel(cat, Journal.Level.TRACE, m * 60_000); Journal.action("détail ${cat.label} $l"); close() }) { Text(l) }
                }
            }
        },
        dismissButton = { TextButton({ Journal.clearLevel(cat); close() }) { Text("Arrêter") } },
    )
}

/**
 * Filters of the log screen (JR-53): level, category, text, and a line touched shows all its
 * fields and the lines that share its transfer or correlation id.
 */
@Composable
fun JournalFilters(onChange: (List<Journal.Event>?) -> Unit) {
    var minLevel by remember { mutableStateOf<Journal.Level?>(null) }
    var cat by remember { mutableStateOf<Journal.Category?>(null) }
    var text by remember { mutableStateOf("") }
    var detail by remember { mutableStateOf(false) }
    val active = minLevel != null || cat != null || text.isNotBlank()
    LaunchedEffect(minLevel, cat, text) {
        while (true) {
            onChange(if (!active) null else Journal.ring().filter { e ->
                (minLevel == null || e.level.ordinal >= minLevel!!.ordinal) && (cat == null || e.category == cat) &&
                    (text.isBlank() || e.text().contains(text, ignoreCase = true))
            }.asReversed())
            kotlinx.coroutines.delay(2000)
        }
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(null to "Tout", Journal.Level.INFO to "Infos", Journal.Level.WARN to "Avertissements", Journal.Level.ERROR to "Erreurs").forEach { (l, n) ->
                FilterChip(minLevel == l, { minLevel = l }, { Text(n) })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(cat == null, { cat = null }, { Text("Toutes catégories") })
            Journal.Category.entries.forEach { c -> FilterChip(cat == c, { cat = if (cat == c) null else c }, { Text(c.label) }) }
        }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Chercher dans le journal") })
        TextButton({ detail = true }) { Text("Journal en détail pour un temps…") }
    }
    if (detail) DetailLevelDialog { detail = false }
}

@Composable
fun EventDetailDialog(e: Journal.Event, close: () -> Unit) {
    val keys = setOf("torrent", "id", "transfert", "pair", "serveur", "recherche", "span")
    val links = e.fields.filterKeys { it in keys }
    val related = remember(e) {
        if (links.isEmpty()) emptyList() else Journal.ring().filter { o -> o.seq != e.seq && links.any { (k, v) -> o.fields[k] == v } }.takeLast(100)
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("${e.category.label} · ${e.level.name.lowercase()}") },
        text = {
            SelectionContainer {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(e.text(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Text("Session ${e.session} · ligne ${e.seq} · ${e.mono} ms depuis le lancement · fil ${e.thread}", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelSmall)
                    if (related.isNotEmpty()) {
                        Text("Lignes liées", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                        related.forEach { Text(it.text(), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Fermer") } },
    )
}
