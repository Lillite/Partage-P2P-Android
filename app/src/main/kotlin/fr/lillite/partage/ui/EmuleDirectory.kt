package fr.lillite.partage.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.social.TorrentFriend
import fr.lillite.partage.ed2k.DirectoryEntry
import fr.lillite.partage.i18n.appText

/**
 * The Partage P2P directory: sign-up (each field of the profile is the user's choice) and the
 * members found on Kad, with a message, their files, friendship, or one picked at random.
 */
@Composable
internal fun DirectoryCard(vm: MainViewModel, onChat: (DirectoryEntry) -> Unit) {
    val settings by vm.settings.collectAsState()
    val e = settings.emule
    val members by vm.directoryMembers.collectAsState()
    val st by vm.directoryState.collectAsState()
    var editing by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("") }
    var picked by remember { mutableStateOf<DirectoryEntry?>(null) }
    var sort by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    var showHidden by rememberSaveable { mutableStateOf(false) }
    // VF-23: opening the directory refreshes it in the background when the last search is old
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val st0 = vm.directoryState.value
        if (!st0.searching && System.currentTimeMillis() - st0.lastSearch > AUTO_REFRESH_MS) vm.directoryRefresh(quiet = true)
    }

    Column(Modifier.fillMaxWidth()) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        if (!e.directoryEnabled) {
            Text(
                appText(R.string.em_emuledirectory_annuaire_reunit_utilisateurs),
                style = MaterialTheme.typography.bodySmall,
            )
        } else {
            Text(
                appText(R.string.em_emuledirectory_inscrit_sous, e.directoryPseudo.ifBlank { e.nickname }) + when {
                    st.publishedAt > 0 -> appText(R.string.em_emuledirectory_fiche_gardee_nud, st.storedOn) + android.text.format.DateUtils.getRelativeTimeSpanString(st.publishedAt) + "."
                    else -> st.note ?: appText(R.string.em_emuledirectory_publication_fiche_kad)
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Row {
            TextButton({ editing = true }) { Text(if (e.directoryEnabled) appText(R.string.em_emuledirectory_fiche) else appText(R.string.em_emuledirectory_inscrire)) }
            // VF-24: the members found so far show on the button while it searches
            TextButton({ vm.directoryRefresh() }, enabled = !st.searching) { Text(if (st.searching) appText(R.string.em_emuledirectory_recherche_trouve, st.found) else appText(R.string.em_emulescreen_actualiser)) }
            TextButton({ picked = vm.directoryRandom() ?: run { vm.copyMessage(appText(R.string.em_emuledirectory_actualise_abord_liste)); null } }, enabled = members.isNotEmpty()) { Text(appText(R.string.em_emuledirectory_hasard)) }
        }
        if (members.size > 8) OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledirectory_pseudo_pays_interet)) }, singleLine = true)
        if (members.size > 1) Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ sort = (sort + 1) % SORTS.size }) { Text(appText(R.string.em_emuleclientstab_tri) + SORTS[sort]) }
            if (e.directoryHidden.isNotEmpty()) TextButton({ showHidden = !showHidden }) {
                Text(if (showHidden) appText(R.string.em_emuledirectory_cacher_masques) else appText(R.string.em_emuledirectory_masques, e.directoryHidden.size))
            }
        }
    }
    val q = filter.trim().lowercase()
    val hiddenList = e.directoryHidden
    val mineList = e.directoryInterests
    // CF-28 to CF-30: search in the profile too, sorted as asked, hidden members left out unless asked;
    // computed once per change, not at each frame (VF-26)
    val shown = remember(members, q, sort, showHidden, hiddenList, mineList) {
        val hidden = hiddenList.toSet()
        members
            .filter { q.isEmpty() || it.pseudo.lowercase().contains(q) || (it.country ?: "").lowercase() == q || it.bio.lowercase().contains(q) || it.interests.any { i -> i.contains(q) } }
            .filter { showHidden || it.userHash !in hidden }
            .let { l ->
                when (sort) {
                    1 -> l.sortedBy { it.pseudo.lowercase() }
                    2 -> l.sortedByDescending { it.fileCount ?: -1 }
                    3 -> l.sortedBy { it.country ?: "zz" }
                    4 -> {
                        val mine = mineList.toSet()
                        l.sortedByDescending { it.interests.count { i -> i in mine } }
                    }
                    5 -> l.sortedByDescending { it.lastSeen }
                    else -> l
                }
            }
    }
    shown.take(SHOWN).forEach { m -> MemberRow(vm, m) { picked = m } }
    if (shown.size > SHOWN) Text(appText(R.string.em_emuleclientstab_autres_affine_recherche, shown.size - SHOWN), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
    if (members.isEmpty() && st.lastSearch > 0) Text(appText(R.string.em_emuledirectory_personne_trouve_derniere), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
    }

    if (editing) ProfileDialog(vm) { editing = false }
    picked?.let { m -> MemberDialog(vm, m, onChat = { picked = null; onChat(m) }) { picked = null } }
}

private const val SHOWN = 200
private val SORTS: List<String>
    get() = listOf(
        appText(R.string.em_emuledirectory_trouves), appText(R.string.em_emuledirectory_tri_pseudo), appText(R.string.em_emuledirectory_tri_fichiers), appText(R.string.em_emuledirectory_tri_pays),
        appText(R.string.em_emuledirectory_interets_communs), appText(R.string.em_emuledirectory_vus_recemment),
    )

/** The directory refreshes itself on opening when its last search is older than this (VF-23). */
private const val AUTO_REFRESH_MS = 10 * 60_000L

@Composable
private fun MemberRow(vm: MainViewModel, m: DirectoryEntry, open: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(vm.flagOf(m.country) + m.pseudo, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            listOfNotNull(
                m.fileCount?.let { appText(R.string.em_emuleclientstab_fichier, it) },
                if (m.openList) appText(R.string.em_emuledirectory_liste_ouverte) else null,
                if (m.firewalled) appText(R.string.em_emulekadtab_derriere_pare_feu) else null,
                // VF-25: how fresh the profile is
                if (m.lastSeen > 0) appText(R.string.em_vu, android.text.format.DateUtils.getRelativeTimeSpanString(m.lastSeen)) else null,
            ).joinToString(" · ").ifEmpty { appText(R.string.em_emuledirectory_fiche_discrete) },
            style = MaterialTheme.typography.bodySmall,
        )
        if (m.bio.isNotBlank()) Text(m.bio, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (m.interests.isNotEmpty()) Text(m.interests.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    HorizontalDivider()
}

@Composable
private fun MemberDialog(vm: MainViewModel, m: DirectoryEntry, onChat: () -> Unit, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(vm.flagOf(m.country) + m.pseudo, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                listOfNotNull(
                    m.fileCount?.let { appText(R.string.em_emuledirectory_partage_fichier, it) },
                    if (m.openList) appText(R.string.em_emuledirectory_liste_fichiers_ouverte) else appText(R.string.em_emuledirectory_liste_ouverte_ses),
                    if (m.firewalled) appText(R.string.em_emuledirectory_derriere_pare_feu) else null,
                ).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (m.bio.isNotBlank()) Text(m.bio, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                if (m.interests.isNotEmpty()) Text(appText(R.string.em_emuledirectory_interets) + m.interests.joinToString(", "), style = MaterialTheme.typography.bodySmall)
                if (m.rooms.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.em_emuledirectory_salons) + m.rooms.joinToString(", "), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton({ close(); vm.joinRoom(m.rooms.first()) }) { Text(appText(R.string.em_emulekadtab_rejoindre)) }
                }
                TextButton(onChat) { Text(appText(R.string.em_emuledownloads_envoyer_message)) }
                TextButton({ vm.askShared(m.host, m.port, m.pseudo, m.userHash) }) { Text(appText(R.string.em_emuledirectory_voir_ses_fichiers)) }
                // RS-143: the member shares the public part of their eMule index; received only on this press
                Ed2kPullSection(vm, m)
                // LF-14: the member publishes their list of public torrents; followed and shown on its page
                if (m.torrentList.isNotEmpty()) {
                    TextButton({
                        val friends = vm.bt.torrentFriends
                        if (friends.list.value.none { it.publicKey == m.torrentList }) friends.add(TorrentFriend(m.torrentList, m.pseudo))
                        close()
                        vm.openSettings("bt-annuaire-torrents")
                    }, Modifier.testTag("annuaire-voir-torrents")) { Text(appText(R.string.lf_annuaire_voir_torrents)) }
                }
                TextButton({ vm.addFriend(m.pseudo, m.host, m.port); vm.copyMessage(appText(R.string.em_emuledownloads_ajoute_tes_amis, m.pseudo)) }) { Text(appText(R.string.em_emuledownloads_ajouter_ami)) }
                val hiddenNow = m.userHash in vm.settings.collectAsState().value.emule.directoryHidden
                Row {
                    TextButton({ if (hiddenNow) vm.unhideMember(m.userHash) else vm.hideMember(m.userHash); close() }) { Text(if (hiddenNow) appText(R.string.em_emuledirectory_plus_masquer) else appText(R.string.em_emuledirectory_masquer)) }
                    TextButton({ vm.reportMember(m.userHash); close() }) { Text(appText(R.string.em_emuledirectory_signaler_spammeur)) }
                }
            }
        },
        confirmButton = { TextButton(close) { Text(appText(R.string.em_emuledownloads_fermer)) } },
    )
    // the list itself opens from the Clients tab around this card (it was drawn twice, one window over the other)
}

/** The profile: each field is shown only if the user wants it (default: nickname and number of files). */
@Composable
private fun ProfileDialog(vm: MainViewModel, close: () -> Unit) {
    val settings by vm.settings.collectAsState()
    val e = settings.emule
    var pseudo by rememberSaveable { mutableStateOf(e.directoryPseudo.ifBlank { e.nickname }) }
    var files by rememberSaveable { mutableStateOf(e.directoryShowFiles) }
    var country by rememberSaveable { mutableStateOf(e.directoryShowCountry) }
    var open by rememberSaveable { mutableStateOf(e.directoryOpenList) }
    var index by rememberSaveable { mutableStateOf(e.directoryShareIndex) }
    var ed2kIndex by rememberSaveable { mutableStateOf(e.directoryShareEd2kIndex) }
    var bio by rememberSaveable { mutableStateOf(e.directoryBio) }
    var interests by rememberSaveable { mutableStateOf(e.directoryInterests.joinToString(", ")) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(appText(R.string.em_emuledirectory_fiche_annuaire)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(pseudo, { pseudo = it.take(fr.lillite.partage.ed2k.Directory.MAX_PSEUDO) }, Modifier.fillMaxWidth(), label = { Text(appText(R.string.em_emuledirectory_pseudo)) }, singleLine = true)
                OutlinedTextField(bio, { bio = it.take(fr.lillite.partage.ed2k.Directory.MAX_BIO) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.em_emuledirectory_presentation_facultatif)) })
                OutlinedTextField(interests, { interests = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(appText(R.string.em_emuledirectory_interets_separes_virgules)) }, singleLine = true)
                Text(appText(R.string.em_emuledirectory_choisis_fiche_montre), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                Toggle(appText(R.string.em_emuledirectory_nombre_fichiers_partages), files) { files = it }
                Toggle(appText(R.string.em_emuledirectory_pays), country) { country = it }
                Toggle(appText(R.string.em_emuledirectory_liste_mes_fichiers), open) { open = it }
                Toggle(appText(R.string.em_emuledirectory_partager_mon_index), index) { index = it }
                if (index) Text(
                    appText(R.string.em_emuledirectory_membres_peuvent_chercher),
                    style = MaterialTheme.typography.bodySmall,
                )
                // RS-143: off by default; nothing of the eMule index leaves the phone before this
                Toggle(appText(R.string.index_emule_echange_partager), ed2kIndex) { ed2kIndex = it }
                if (ed2kIndex) Text(appText(R.string.index_emule_echange_partager_aide), style = MaterialTheme.typography.bodySmall)
                Text(
                    appText(R.string.em_emuledirectory_fiche_contient_aussi),
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            TextButton({
                vm.updateEmule {
                    it.copy(
                        directoryEnabled = true, directoryPseudo = pseudo.trim(), directoryShowFiles = files,
                        directoryShowCountry = country, directoryOpenList = open, directoryShareIndex = index,
                        directoryShareEd2kIndex = ed2kIndex,
                        directoryBio = fr.lillite.partage.ed2k.Directory.cleanText(bio, fr.lillite.partage.ed2k.Directory.MAX_BIO),
                        directoryInterests = fr.lillite.partage.ed2k.Directory.words(interests.split(','), fr.lillite.partage.ed2k.Directory.MAX_INTERESTS),
                    )
                }
                close()
            }, enabled = pseudo.isNotBlank()) { Text(if (e.directoryEnabled) appText(R.string.em_emuledownloads_enregistrer) else appText(R.string.em_emuledirectory_inscrire)) }
        },
        dismissButton = {
            Row {
                if (e.directoryEnabled) TextButton({ vm.updateEmule { it.copy(directoryEnabled = false) }; close() }) { Text(appText(R.string.em_emuledirectory_quitter_annuaire)) }
                TextButton(close) { Text(appText(R.string.em_emuledownloads_annuler)) }
            }
        },
    )
}

@Composable
private fun Toggle(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = set).padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(value, null)
    }
}
