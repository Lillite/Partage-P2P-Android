package fr.lillite.partage.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.SharePriority
import kotlinx.coroutines.launch
import fr.lillite.partage.ed2k.SharedEntry
import kotlinx.coroutines.delay

/** Recomposes every [ms]: upload figures live in atomic counters, not in flows. */
@Composable
private fun ticker(ms: Long): Int {
    var t by remember { mutableIntStateOf(0) }
    WhileVisible(ms) { while (true) { delay(ms); t++ } }
    return t
}

private enum class ShareSort(val label: String) { NAME("Nom"), SIZE("Taille"), REQUESTS("Demandes"), SENT("Envoyé"), PRIORITY("Priorité"), RARE("Les plus rares") }

/** Partagés: every shared file, hashing progress, priorities and ed2k links. */
@Composable
fun EmuleSharedTab(vm: MainViewModel) {
    val files by vm.sharedFiles.collectAsState()
    val hashing by vm.hashing.collectAsState()
    val settings by vm.settings.collectAsState()
    @Suppress("UNUSED_VARIABLE") val tick = ticker(2_000)
    var filter by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(ShareSort.NAME) }
    var session by rememberSaveable { mutableStateOf(false) }
    var open by remember { mutableStateOf<SharedEntry?>(null) }
    var copyAll by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    val shown = files.filter { filter.isBlank() || it.known.name.contains(filter.trim(), ignoreCase = true) }.let { l ->
        when (sort) {
            ShareSort.NAME -> l.sortedBy { it.known.name.lowercase() }
            ShareSort.SIZE -> l.sortedByDescending { it.known.size }
            ShareSort.REQUESTS -> l.sortedByDescending { if (session) it.sessionRequests.get() else it.requests.get() }
            ShareSort.SENT -> l.sortedByDescending { if (session) it.sessionTransferred.get() else it.transferred.get() }
            ShareSort.PRIORITY -> l.sortedByDescending { it.known.priority.factor }
            // Unknown rarity (-1) last: only files already looked up on Kad can be called rare.
            ShareSort.RARE -> l.sortedBy { if (it.networkSources < 0) Int.MAX_VALUE else it.networkSources }
        }
    }

    val makeCollection = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri -> uri?.let { u -> vm.writeCollection(u, shown.map { it.known.md4Hex }) } }
    if (copyAll) BatchLinksDialog(shown, { copyAll = false }) { text, n ->
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ed2k", text))
        vm.copyMessage("$n lien(s) copié(s)")
        copyAll = false
    }

    Column(Modifier.fillMaxSize()) {
        hashing?.let { h ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        if (h.paused) "Hachage en pause (en attente du chargeur)" else "Hachage : ${h.name}",
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (h.size > 0) LinearProgressIndicator({ (h.done.toFloat() / h.size).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    Text(
                        "${Format.size(h.done)} sur ${Format.size(h.size)}" + if (h.waiting > 0) " · ${h.waiting} fichier(s) en attente" else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${Format.count(files.size.toLong())} fichiers · ${Format.size(files.sumOf { it.known.size })}" +
                    if (settings.emule.shareFolders.isNotEmpty()) " · ${settings.emule.shareFolders.size} dossier(s) en plus" else "",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            )
            TextButton({ vm.rescanShared() }) { Text("Analyser") }
        }
        if (files.isNotEmpty()) Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton({ copyAll = true }) { Text("Copier les liens") }
            TextButton({ makeCollection.launch("Partage P2P.emulecollection") }) { Text("Créer une collection") }
        }
        OutlinedTextField(
            filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true, placeholder = { Text("Filtrer par nom") },
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShareSort.entries.forEach { s -> FilterChip(sort == s, { sort = s }, label = { Text(s.label) }) }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!session, { session = false }, label = { Text("Depuis toujours") })
            FilterChip(session, { session = true }, label = { Text("Cette session") })
        }
        Box(Modifier.weight(1f)) {
            if (files.isEmpty()) {
                Text(
                    if (hashing != null) "Premier hachage en cours : les fichiers apparaissent une fois leur empreinte calculée."
                    else "Rien de partagé pour l'instant. Tes téléchargements eMule terminés le sont d'office ; ajoute des dossiers dans Réglages › eMule › Partage.",
                    Modifier.padding(16.dp),
                )
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(shown, key = { it.known.md4Hex }) { f ->
                        SharedRow(f, session) { open = f }
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    open?.let { f -> SharedDialog(vm, f) { open = null } }
}

@Composable
private fun SharedRow(f: SharedEntry, session: Boolean, onClick: () -> Unit) {
    val k = f.known
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(k.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
        val req = if (session) f.sessionRequests.get() else f.requests.get()
        val acc = if (session) f.sessionAccepts.get() else f.accepts.get()
        val sent = if (session) f.sessionTransferred.get() else f.transferred.get()
        Text(
            "${Format.size(k.size)} · priorité ${k.priority.label}" +
                (if (k.priority == SharePriority.AUTO) " (${autoLabel(f)})" else "") +
                " · $req demandes · $acc envois · ${Format.size(sent)} envoyés" +
                (if (f.queued > 0) " · ${f.queued} en file" else "") + rarityLabel(f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Copies the links of the files shown (ED-64): plain, HTML or BBCode, with or without AICH. */
@Composable
private fun BatchLinksDialog(files: List<SharedEntry>, close: () -> Unit, copy: (String, Int) -> Unit) {
    var style by remember { mutableStateOf(fr.lillite.partage.core.Links.LinkStyle.PLAIN) }
    var aich by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Copier ${files.size} lien(s)") },
        text = {
            Column {
                fr.lillite.partage.core.Links.LinkStyle.entries.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { style = s }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(style == s, { style = s }); Text(s.label)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(aich, { aich = it }); Text("Avec la racine AICH (h=)")
                }
                Text("Ce sont les fichiers affichés : filtre la liste d'abord pour n'en copier qu'une partie.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({
                val text = files.joinToString("\n") { f ->
                    val k = f.known
                    val link = fr.lillite.partage.core.Links.ed2kLink(k.name, k.size, k.md4Hex, if (aich) k.aichBase32 else null, emptyList(), emptyList())
                    fr.lillite.partage.core.Links.styled(link, k.name, k.size, style)
                }
                copy(text, files.size)
            }) { Text("Copier") }
        },
        dismissButton = { TextButton(close) { Text("Annuler") } },
    )
}

/** Other copies Kad knows (looked up one file every 3 min, each once a day). */
private fun rarityLabel(f: SharedEntry) = when (val n = f.networkSources) {
    -1 -> ""
    0 -> " · rare : personne d'autre sur Kad"
    in 1..2 -> " · rare : $n autre(s) source(s) sur Kad"
    else -> " · $n autres sources sur Kad"
}

/** What AUTO means right now (eMule's rule: by the number of clients waiting for the file). */
private fun autoLabel(f: SharedEntry) = when {
    f.queued > 20 -> SharePriority.LOW.label
    f.queued > 1 -> SharePriority.NORMAL.label
    else -> SharePriority.HIGH.label
}

@Composable
private fun SharedDialog(vm: MainViewModel, f: SharedEntry, close: () -> Unit) {
    val ctx = LocalContext.current
    val k = f.known
    var priority by remember { mutableStateOf(k.priority) }
    var rating by remember { mutableStateOf(k.rating) }
    var comment by remember { mutableStateOf(k.comment) }
    var others by remember { mutableStateOf<List<fr.lillite.partage.ed2k.KadNote>?>(null) }
    var loadingNotes by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = close,
        title = { Text(k.name, maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("${Format.size(k.size)} · ${k.parts.size.coerceAtLeast(1)} partie(s)", style = MaterialTheme.typography.bodySmall)
                Text("MD4 : ${k.md4Hex.uppercase()}", style = MaterialTheme.typography.bodySmall)
                k.aichBase32?.let { Text("AICH : $it", style = MaterialTheme.typography.bodySmall) }
                Text(
                    "Depuis toujours : ${f.requests.get()} demandes, ${f.accepts.get()} envois, ${Format.size(f.transferred.get())}\n" +
                        "Cette session : ${f.sessionRequests.get()} demandes, ${f.sessionAccepts.get()} envois, ${Format.size(f.sessionTransferred.get())}",
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                val settings by vm.settings.collectAsState()
                val power = k.md4Hex.lowercase() in settings.emule.powerShare
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("PowerShare", fontWeight = FontWeight.SemiBold)
                        Text("Servi avant la file d'attente, pour diffuser un fichier rare", style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(power, { vm.setPowerShare(k.md4Hex, it) })
                }
                val release = k.md4Hex.lowercase() in settings.emule.releaseFiles
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Bonus de sortie", fontWeight = FontWeight.SemiBold)
                        Text("Tu viens de le publier : ses demandeurs comptent double temps d'attente", style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(release, { vm.setReleaseBonus(k.md4Hex, it) })
                }
                var friendsOnly by remember(k.md4Hex) { mutableStateOf(vm.isFriendsOnly(k.md4Hex)) }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Amis seulement", fontWeight = FontWeight.SemiBold)
                        Text("Ni serveurs ni Kad : seuls tes amis le voient et le téléchargent", style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(friendsOnly, { friendsOnly = it; vm.setFriendsOnly(k.md4Hex, it) })
                }
                val spread = remember(k.md4Hex) { vm.spreadOf(k.md4Hex) }
                Text("Diffusion (cette session)", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                if (spread == null) Text("Rien envoyé depuis le démarrage.", style = MaterialTheme.typography.bodySmall)
                else SpreadBar(spread)
                Text("Priorité d'envoi", Modifier.padding(top = 10.dp), fontWeight = FontWeight.SemiBold)
                listOf(SharePriority.AUTO, SharePriority.VERY_LOW, SharePriority.LOW, SharePriority.NORMAL, SharePriority.HIGH, SharePriority.RELEASE).forEach { p ->
                    Row(Modifier.fillMaxWidth().clickable { priority = p }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(priority == p, { priority = p })
                        Column {
                            Text(p.label.replaceFirstChar { it.uppercase() })
                            if (p == SharePriority.AUTO) Text("Selon le nombre de clients en file pour ce fichier", style = MaterialTheme.typography.bodySmall)
                            if (p == SharePriority.RELEASE) Text("Pour diffuser un fichier que tu publies : passe devant tout le reste", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text("Ma note et mon commentaire (publiés dans Kad)", Modifier.padding(top = 10.dp), fontWeight = FontWeight.SemiBold)
                fr.lillite.partage.ed2k.KadNote.RATINGS.forEachIndexed { i, label ->
                    Row(Modifier.fillMaxWidth().clickable { rating = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(rating == i, { rating = i })
                        Text(label)
                    }
                }
                androidx.compose.material3.OutlinedTextField(
                    comment, { comment = it.take(fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT) },
                    Modifier.fillMaxWidth(), label = { Text("Commentaire") }, singleLine = true,
                    supportingText = { Text("${comment.length}/${fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT}") },
                )
                TextButton({
                    loadingNotes = true
                    scope.launch { others = runCatching { vm.kadNotes(k.md4Hex, k.size) }.getOrDefault(emptyList()); loadingNotes = false }
                }, enabled = !loadingNotes) { Text(if (loadingNotes) "Recherche des notes dans Kad…" else "Voir les notes des autres (Kad)") }
                others?.let { list ->
                    if (list.isEmpty()) Text("Aucune note trouvée dans Kad.", style = MaterialTheme.typography.bodySmall)
                    list.forEach { n ->
                        Text(
                            fr.lillite.partage.ed2k.KadNote.RATINGS[n.rating] + (if (n.comment.isNotBlank()) " : « ${n.comment} »" else "") +
                                (if (n.fileName.isNotBlank() && n.fileName != k.name) "\n  (nommé ${n.fileName})" else ""),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Row(Modifier.padding(top = 8.dp)) {
                    TextButton({
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("ed2k", k.link()))
                    }) { Text("Copier le lien ed2k") }
                    TextButton({
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, k.link()), null))
                    }) { Text("Partager") }
                }
            }
        },
        confirmButton = {
            TextButton({
                if (priority != k.priority) vm.setSharePriority(k.md4Hex, priority)
                if (rating != k.rating || comment.trim() != k.comment) vm.setNote(k.md4Hex, rating, comment.trim())
                close()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(close) { Text("Fermer") } },
    )
}

/**
 * Spread bar (ED-49): each 180 KiB block of the file, darker the more often it went out in full.
 * Holes show what nobody got from us yet.
 */
@Composable
private fun SpreadBar(counts: IntArray) {
    val empty = MaterialTheme.colorScheme.surfaceVariant
    val full = MaterialTheme.colorScheme.primary
    val max = (counts.maxOrNull() ?: 0).coerceAtLeast(1)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(14.dp)) {
        val w = size.width / counts.size
        drawRect(empty)
        counts.forEachIndexed { i, c ->
            if (c > 0) drawRect(full.copy(alpha = 0.25f + 0.75f * c / max), topLeft = androidx.compose.ui.geometry.Offset(i * w, 0f), size = androidx.compose.ui.geometry.Size(maxOf(w, 1f), size.height))
        }
    }
    val sent = counts.count { it > 0 }
    Text(
        "$sent bloc(s) sur ${counts.size} envoyés au moins une fois · copie complète ${counts.minOrNull() ?: 0} fois · bloc le plus envoyé $max fois",
        style = MaterialTheme.typography.bodySmall,
    )
}

/** Envois: clients being served, then our waiting queue with eMule's score and rank. */
@Composable
fun EmuleUploadsTab(vm: MainViewModel) {
    val up by vm.uploadState.collectAsState()
    val settings by vm.settings.collectAsState()
    val link by vm.link.collectAsState()
    val e = settings.emule
    val mobile = link == fr.lillite.partage.Link.MOBILE
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                val off = when {
                    !e.uploadEnabled -> "Envoi désactivé (Réglages › eMule › Envoi)"
                    mobile && !e.uploadOnMobile -> "Envoi en pause sur données mobiles (Réglages › eMule › Envoi)"
                    else -> null
                }
                off?.let { Text(it, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error) }
                val limit = if (mobile) e.uploadLimitMobile else e.uploadLimitWifi
                Text(
                    "↑ ${Format.rate(up.rate)}" + (if (limit > 0) " (limite $limit Ko/s)" else if (limit == fr.lillite.partage.AUTO_LIMIT) " (limite auto)" else "") +
                        " · ${up.uploads.size}/${up.slots} slots" + (if (e.uploadSlots == 0) " auto" else "") +
                        " · ${Format.count(up.queue.size.toLong())} en file · ${Format.size(up.sessionSent)} envoyés cette session",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalDivider()
            Text("Envois en cours", Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (up.uploads.isEmpty()) item { Text("Personne en cours.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
        items(up.uploads, key = { "u" + it.client }) { u ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(u.file, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${vm.flagOf(u.country)}${u.client} (${u.software}) · ${Format.rate(u.rate)} · ${Format.size(u.sent)} · ${duration((System.currentTimeMillis() - u.since) / 1000)}" +
                        " · crédits ×${"%.1f".format(u.credit)}" +
                        (u.remainingSec?.let { " · fin de session dans ${duration(it)}" } ?: "") +
                        (u.reason?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
        }
        item {
            Text("File d'attente", Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                "Score = attente en secondes × crédits × priorité du fichier ÷ 10 ; le meilleur score prend le prochain slot.",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (up.queue.isEmpty()) item { Text("Personne en attente.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
        items(up.queue, key = { "q" + it.client }) { w ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text("${w.rank}. ${w.file}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${vm.flagOf(w.country)}${w.client} (${w.software}) · attend depuis ${duration(w.waitingSec)} · score ${Format.count(w.score)}" +
                        (if (w.lowId) " · ID basse" else "") + (w.note?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
        }
    }
}

private fun duration(sec: Long): String = when {
    sec < 60 -> "$sec s"
    sec < 3600 -> "${sec / 60} min"
    else -> "${sec / 3600} h ${(sec % 3600) / 60} min"
}
