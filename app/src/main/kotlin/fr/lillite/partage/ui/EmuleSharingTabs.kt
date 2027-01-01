package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.TextOut
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.SharePriority
import fr.lillite.partage.ed2k.SharedEntry
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Recomposes every [ms]: upload figures live in atomic counters, not in flows. */
@Composable
private fun ticker(ms: Long): Int {
    var t by remember { mutableIntStateOf(0) }
    WhileVisible(ms) { while (true) { delay(ms); t++ } }
    return t
}

private enum class ShareSort(@androidx.annotation.StringRes private val labelRes: Int) {
    NAME(R.string.em_emuledownloads_nom), SIZE(R.string.em_emuledownloads_taille), REQUESTS(R.string.em_emulesharingtabs_demandes),
    SENT(R.string.em_emulesharingtabs_envoye), PRIORITY(R.string.em_emuledownloads_priorite), RARE(R.string.em_emulesharingtabs_plus_rares),
    ;

    /** Lot L3: read in the app's language when shown. */
    val label: String get() = appText(labelRes)
}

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
        if (TextOut.copy(ctx, "ed2k", text)) vm.copyMessage(appText(R.string.em_emulesharingtabs_lien_copie, n))
        copyAll = false
    }

    Column(Modifier.fillMaxSize()) {
        hashing?.let { h ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(
                        if (h.paused) appText(R.string.em_emulesharingtabs_hachage_pause_attente)
                        else if (h.checking) appText(R.string.em_partages_verification, h.name) else appText(R.string.em_emulesharingtabs_hachage, h.name),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (h.size > 0) LinearProgressIndicator({ (h.done.toFloat() / h.size).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(vertical = 4.dp))
                    Text(
                        appText(R.string.em_emulesharingtabs_text, Format.size(h.done), Format.size(h.size)) + if (h.waiting > 0) appText(R.string.em_emulesharingtabs_fichier_attente, h.waiting) else "",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (h.stoppable) TextButton({ vm.stopRecheckShared() }) { Text(appText(R.string.em_partages_arreter)) }
                }
            }
        }
        SharePrivacyBanner(vm)
        DamagedFiles(vm)
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                appText(R.string.em_emulesharingtabs_fichiers, Format.count(files.size.toLong()), Format.size(files.sumOf { it.known.size })) +
                    if (settings.emule.shareFolders.isNotEmpty()) appText(R.string.em_emulesharingtabs_dossier_plus, settings.emule.shareFolders.size) else "",
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            )
            TextButton({ vm.rescanShared() }) { Text(appText(R.string.em_emulesharingtabs_analyser)) }
        }
        if (files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            TextButton({ vm.recheckShared(files.map { it.source.path }) }) { Text(appText(R.string.em_partages_tout_verifier)) }
            TextButton({ copyAll = true }) { Text(appText(R.string.em_emulesharingtabs_copier_liens)) }
            TextButton({ makeCollection.launch(appText(R.string.em_emulesharingtabs_partage_emulecollection)) }) { Text(appText(R.string.em_emulesharingtabs_creer_collection)) }
        }
        OutlinedTextField(
            filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true, placeholder = { Text(appText(R.string.em_emulesharingtabs_filtrer_nom)) },
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ShareSort.entries.forEach { s -> FilterChip(sort == s, { sort = s }, label = { Text(s.label) }) }
        }
        Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!session, { session = false }, label = { Text(appText(R.string.em_emulescreen_depuis_toujours)) })
            FilterChip(session, { session = true }, label = { Text(appText(R.string.em_emulescreen_cette_session)) })
        }
        Box(Modifier.weight(1f)) {
            if (files.isEmpty()) {
                Text(
                    if (hashing != null) appText(R.string.em_emulesharingtabs_premier_hachage_cours)
                    else appText(R.string.em_emulesharingtabs_rien_partage_instant),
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

/** ED-98: files found damaged and no longer shared; nothing is deleted. */
@Composable
private fun DamagedFiles(vm: MainViewModel) {
    val damaged by vm.damagedFiles.collectAsState()
    if (damaged.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().clickable { open = true }) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(appText(R.string.em_partages_abimes, damaged.size), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(appText(R.string.em_partages_abimes_appuie), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(appText(R.string.em_partages_abimes, damaged.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(appText(R.string.em_partages_abimes_aide), style = MaterialTheme.typography.bodySmall)
                damaged.forEach { f ->
                    Text(f.name, Modifier.padding(top = 10.dp), fontWeight = FontWeight.SemiBold)
                    Text(appText(R.string.em_partages_abime_parties, f.badParts, f.parts, Format.size(f.size)), style = MaterialTheme.typography.bodySmall)
                    TextButton({ vm.recheckShared(listOf(f.path)) }) { Text(appText(R.string.em_partages_reverifier)) }
                    TextButton({ vm.shareDamagedAsNew(f.path) }) { Text(appText(R.string.em_partages_tel_quel)) }
                }
            }
        },
        confirmButton = { TextButton({ open = false }) { Text(appText(R.string.em_emuledownloads_fermer)) } },
    )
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
            appText(R.string.em_emulesharingtabs_priorite, Format.size(k.size), k.priority.label) +
                (if (k.priority == SharePriority.AUTO) " (${autoLabel(f)})" else "") +
                appText(R.string.em_emulesharingtabs_demandes_envois_envoyes, req, acc, Format.size(sent)) +
                (if (f.queued > 0) appText(R.string.em_emulesharingtabs_file, f.queued) else "") + rarityLabel(f),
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
        title = { Text(appText(R.string.em_emulesharingtabs_copier_lien, files.size)) },
        text = {
            Column {
                fr.lillite.partage.core.Links.LinkStyle.entries.forEach { s ->
                    Row(Modifier.fillMaxWidth().radioRow(style == s) { style = s }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(style == s, null, RowControl)
                        Text(s.label)
                    }
                }
                Row(Modifier.toggleable(aich, role = Role.Checkbox, onValueChange = { aich = it }), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(aich, null); Text(appText(R.string.em_emulesharingtabs_racine_aich))
                }
                Text(appText(R.string.em_emulesharingtabs_sont_fichiers_affiches), style = MaterialTheme.typography.bodySmall)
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
            }) { Text(appText(R.string.em_emuledownloads_copier)) }
        },
        dismissButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_annuler)) } },
    )
}

/** Other copies Kad knows (looked up one file every 3 min, each once a day). */
private fun rarityLabel(f: SharedEntry) = when (val n = f.networkSources) {
    -1 -> ""
    0 -> appText(R.string.em_emulesharingtabs_rare_personne_autre)
    in 1..2 -> appText(R.string.em_emulesharingtabs_rare_autre_source, n)
    else -> appText(R.string.em_emulesharingtabs_autres_sources_kad, n)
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
    @Suppress("UNUSED_VARIABLE") val tick = ticker(2_000) // a check may end while this is open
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
                Text(appText(R.string.em_emulesharingtabs_partie, Format.size(k.size), k.parts.size.coerceAtLeast(1)), style = MaterialTheme.typography.bodySmall)
                Text("MD4 : ${k.md4Hex.uppercase()}", style = MaterialTheme.typography.bodySmall)
                k.aichBase32?.let { Text(appText(R.string.em_emulesharingtabs_aich, it), style = MaterialTheme.typography.bodySmall) }
                Text(
                    appText(R.string.em_emulesharingtabs_depuis_toujours_demandes, f.requests.get(), f.accepts.get(), Format.size(f.transferred.get()), f.sessionRequests.get(), f.sessionAccepts.get(), Format.size(f.sessionTransferred.get())),
                    Modifier.padding(top = 6.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (k.checked > 0) Text(
                    appText(R.string.em_partages_verifie_le, java.text.DateFormat.getDateInstance().format(java.util.Date(k.checked * 1000))),
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton({ vm.recheckShared(listOf(f.source.path)) }) { Text(appText(R.string.em_partages_verifier)) }
                val settings by vm.settings.collectAsState()
                val power = k.md4Hex.lowercase() in settings.emule.powerShare
                Row(Modifier.fillMaxWidth().toggleable(power, role = Role.Switch, onValueChange = { vm.setPowerShare(k.md4Hex, it) }).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(appText(R.string.em_emulesharingtabs_powershare), fontWeight = FontWeight.SemiBold)
                        Text(appText(R.string.em_emulesharingtabs_servi_avant_file), style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(power, null)
                }
                val release = k.md4Hex.lowercase() in settings.emule.releaseFiles
                Row(Modifier.fillMaxWidth().toggleable(release, role = Role.Switch, onValueChange = { vm.setReleaseBonus(k.md4Hex, it) }).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(appText(R.string.em_emulesharingtabs_bonus_sortie), fontWeight = FontWeight.SemiBold)
                        Text(appText(R.string.em_emulesharingtabs_viens_publier_ses), style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(release, null)
                }
                var friendsOnly by remember(k.md4Hex) { mutableStateOf(vm.isFriendsOnly(k.md4Hex)) }
                Row(
                    Modifier.fillMaxWidth().toggleable(friendsOnly, role = Role.Switch, onValueChange = { friendsOnly = it; vm.setFriendsOnly(k.md4Hex, it) }).padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(appText(R.string.em_emulesharingtabs_amis_seulement), fontWeight = FontWeight.SemiBold)
                        Text(appText(R.string.em_emulesharingtabs_serveurs_kad_seuls), style = MaterialTheme.typography.bodySmall)
                    }
                    androidx.compose.material3.Switch(friendsOnly, null)
                }
                val spread = remember(k.md4Hex) { vm.spreadOf(k.md4Hex) }
                Text(appText(R.string.em_emulesharingtabs_diffusion_cette_session), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
                if (spread == null) Text(appText(R.string.em_emulesharingtabs_rien_envoye_depuis), style = MaterialTheme.typography.bodySmall)
                else SpreadBar(spread)
                Text(appText(R.string.em_emulesharingtabs_priorite_envoi), Modifier.padding(top = 10.dp), fontWeight = FontWeight.SemiBold)
                listOf(SharePriority.AUTO, SharePriority.VERY_LOW, SharePriority.LOW, SharePriority.NORMAL, SharePriority.HIGH, SharePriority.RELEASE).forEach { p ->
                    Row(Modifier.fillMaxWidth().radioRow(priority == p) { priority = p }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(priority == p, null, RowControl)
                        Column {
                            Text(p.label.replaceFirstChar { it.uppercase() })
                            if (p == SharePriority.AUTO) Text(appText(R.string.em_emulesharingtabs_selon_nombre_clients), style = MaterialTheme.typography.bodySmall)
                            if (p == SharePriority.RELEASE) Text(appText(R.string.em_emulesharingtabs_diffuser_fichier_publies), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Text(appText(R.string.em_emulesharingtabs_note_mon_commentaire), Modifier.padding(top = 10.dp), fontWeight = FontWeight.SemiBold)
                fr.lillite.partage.ed2k.KadNote.RATINGS.forEachIndexed { i, label ->
                    Row(Modifier.fillMaxWidth().radioRow(rating == i) { rating = i }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(rating == i, null, RowControl)
                        Text(label)
                    }
                }
                androidx.compose.material3.OutlinedTextField(
                    comment, { comment = it.take(fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT) },
                    Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledownloads_commentaire)) }, singleLine = true,
                    supportingText = { Text("${comment.length}/${fr.lillite.partage.ed2k.SharedFiles.MAX_COMMENT}") },
                )
                TextButton({
                    loadingNotes = true
                    scope.launch { others = runCatching { vm.kadNotes(k.md4Hex, k.size) }.getOrDefault(emptyList()); loadingNotes = false }
                }, enabled = !loadingNotes) { Text(if (loadingNotes) appText(R.string.em_emulesharingtabs_recherche_notes_kad) else appText(R.string.em_emulesharingtabs_voir_notes_autres)) }
                others?.let { list ->
                    if (list.isEmpty()) Text(appText(R.string.em_emulesharingtabs_aucune_note_trouvee), style = MaterialTheme.typography.bodySmall)
                    list.forEach { n ->
                        Text(
                            fr.lillite.partage.ed2k.KadNote.RATINGS[n.rating].let { r -> if (n.comment.isNotBlank()) appText(R.string.em_libelle_valeur, r, appText(R.string.em_citation, n.comment)) else r } +
                                (if (n.fileName.isNotBlank() && n.fileName != k.name) appText(R.string.em_emulesharingtabs_nomme, n.fileName) else ""),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Row(Modifier.padding(top = 8.dp)) {
                    TextButton({
                        TextOut.copy(ctx, "ed2k", k.link())
                    }) { Text(appText(R.string.em_emulesharingtabs_copier_lien2)) }
                    TextButton({
                        TextOut.share(ctx, null, k.link())
                    }) { Text(appText(R.string.em_emuledownloads_partager)) }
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
        dismissButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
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
        appText(R.string.em_emulesharingtabs_bloc_envoyes_moins, sent, counts.size, counts.minOrNull() ?: 0, max),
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
    val friends = vm.friends.collectAsState().value.mapNotNull { it.userHash }.toSet()
    val mobile = link == fr.lillite.partage.Link.MOBILE
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                val off = when {
                    !e.uploadEnabled -> appText(R.string.em_emulesharingtabs_envoi_desactive_reglages)
                    mobile && !e.uploadOnMobile -> appText(R.string.em_emulesharingtabs_envoi_pause_donnees)
                    else -> null
                }
                off?.let { Text(it, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error) }
                val limit = if (mobile) e.uploadLimitMobile else e.uploadLimitWifi
                Text(
                    "↑ ${Format.rate(up.rate)}" + (if (limit > 0) appText(R.string.em_emulesharingtabs_limite, limit) else if (limit == fr.lillite.partage.AUTO_LIMIT) appText(R.string.em_emulesharingtabs_limite_auto) else "") +
                        appText(R.string.em_emulesharingtabs_slots, up.uploads.size, up.slots) + (if (e.uploadSlots == 0) " auto" else "") +
                        appText(R.string.em_emulesharingtabs_file_envoyes_cette, Format.count(up.queue.size.toLong()), Format.size(up.sessionSent)),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            HorizontalDivider()
            Text(appText(R.string.em_emulesharingtabs_envois_cours), Modifier.padding(start = 16.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        if (up.uploads.isEmpty()) item { Text(appText(R.string.em_emulesharingtabs_personne_cours), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
        items(up.uploads, key = { "u" + it.user }) { u ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text(u.file, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ClientLine(
                    u.software, friend = u.user in friends,
                    text = appText(R.string.em_emulesharingtabs_credits, vm.flagOf(u.country), u.client, u.software, Format.rate(u.rate), Format.size(u.sent), duration((System.currentTimeMillis() - u.since) / 1000), "%.1f".format(u.credit)) +
                        (u.remainingSec?.let { appText(R.string.em_emulesharingtabs_fin_session, duration(it)) } ?: "") +
                        (u.reason?.let { " · $it" } ?: ""),
                )
            }
            HorizontalDivider()
        }
        item {
            Text(appText(R.string.em_emulescreen_file_attente), Modifier.padding(start = 16.dp, top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(
                appText(R.string.em_emulesharingtabs_score_attente_secondes),
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (up.queue.isEmpty()) item { Text(appText(R.string.em_emulesharingtabs_personne_attente), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall) }
        items(up.queue, key = { "q" + it.user }) { w ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Text("${w.rank}. ${w.file}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                ClientLine(
                    w.software, friend = w.user in friends,
                    text = appText(R.string.em_emulesharingtabs_attend_depuis_score, vm.flagOf(w.country), w.client, w.software, duration(w.waitingSec), Format.count(w.score)) +
                        (if (w.lowId) appText(R.string.em_emulesharingtabs_basse) else "") + (w.note?.let { " · $it" } ?: ""),
                )
            }
            HorizontalDivider()
        }
    }
}

/** ED-99: a client we send to or that waits: the mark of its software, a star and the accent colour for a friend. */
@Composable
private fun ClientLine(software: String, friend: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SoftwareBadge(software)
        Text(
            if (friend) appText(R.string.em_client_ami, text) else text, Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = if (friend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun duration(sec: Long): String = when {
    sec < 60 -> "$sec s"
    sec < 3600 -> appText(R.string.em_emuledownloads_min, sec / 60)
    else -> appText(R.string.em_emulesharingtabs_min, sec / 3600, (sec % 3600) / 60)
}
