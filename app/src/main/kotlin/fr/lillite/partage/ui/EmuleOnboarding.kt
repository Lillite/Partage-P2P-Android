package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.lillite.partage.MainViewModel

/**
 * EM-20 to EM-22: eMule in three sentences, the automatic profile already chosen (and why), eMule
 * connecting live, and mobile data. Nothing blocks: « Suivant » works at any time.
 */
@Composable
fun EmuleStep(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val st by vm.ed2kState.collectAsState()
    val link by vm.link.collectAsState()
    var profiles by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf(false) }
    val e = s.emule
    // EM-21: eMule starts here, so that the user sees it connect
    LaunchedEffect(Unit) { if (!st.running) runCatching { vm.ensureRunning() } }
    StepTitle("eMule")
    StepText("eMule est un vieux réseau de partage, idéal pour les fichiers anciens ou rares. Il a deux parties : des serveurs, et Kad, le réseau sans serveur.")
    StepText("Tout est déjà réglé : l'appli se connecte seule, ouvre les ports de ta box si elle le permet, et choisit les réglages pour ton téléphone.")
    StepText("Tu peux télécharger tout de suite ; les sources arrivent en quelques minutes.")
    val choice = remember(e.profile, e.profileAuto) { vm.emuleAutoChoice() }
    val profile = fr.lillite.partage.EmuleProfile.of(e.profile)
    Text(if (e.profileAuto) "Profil : Automatique (${profile.label})" else "Profil : ${profile.label}", fontWeight = FontWeight.SemiBold)
    Text(if (e.profileAuto) choice.reason else profile.help, style = MaterialTheme.typography.bodySmall)
    TextButton({ profiles = true }) { Text("Choisir un autre profil") }
    // EM-21: live lines, with the plain words of the health check
    Text("En direct", fontWeight = FontWeight.SemiBold)
    Text(if (st.knownServers > 0) "Liste des serveurs chargée : ${st.knownServers} serveurs" else "Liste des serveurs : chargement…", style = MaterialTheme.typography.bodySmall)
    if (s.ed2k) Text(
        st.server?.let { "Connecté à ${it.server.name}" } ?: st.connecting?.let { "Connexion à ${it.name}…" } ?: if (st.running) "Recherche d'un serveur…" else "eMule démarre…",
        style = MaterialTheme.typography.bodySmall,
    )
    if (s.kad) Text(st.kad?.let { "Kad : ${it.contacts} contacts" + if (it.firewalled) ", derrière un pare-feu" else ", ouvert" } ?: "Kad démarre…", style = MaterialTheme.typography.bodySmall)
    st.server?.let { srv ->
        Text(if (srv.highId) "ID haute" else "ID basse", fontWeight = FontWeight.SemiBold)
        Text(
            if (srv.highId) fr.lillite.partage.ed2k.EmuleHealth.HIGH_ID
            else fr.lillite.partage.ed2k.EmuleHealth.LOW_ID + if (link == fr.lillite.partage.Link.MOBILE) " " + fr.lillite.partage.ed2k.EmuleHealth.CGNAT else "",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    TextButton({ health = true }) { Text("Voir l'état complet d'eMule") }
    // EM-22: on by default (maintainer's rule: everything at full)
    StepSwitch(
        "eMule aussi en données mobiles",
        "Consomme du forfait. En 4G/5G l'opérateur partage ton adresse (CGNAT) : ID basse presque sûre, mais eMule marche.",
        e.onMobile,
    ) { v -> vm.updateEmule { it.copy(onMobile = v) } }
    if (profiles) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { profiles = false },
            title = { Text("Profil eMule") },
            text = {
                Column {
                    TextButton({ vm.applyEmuleAuto(); profiles = false }) { Text("Automatique (conseillé) : " + choice.profile.label) }
                    fr.lillite.partage.EmuleProfile.entries.forEach { p -> TextButton({ vm.applyEmuleProfile(p); profiles = false }) { Text(p.label) } }
                }
            },
            confirmButton = { TextButton({ profiles = false }) { Text("Fermer") } },
        )
    }
    if (health) EmuleHealthScreen(vm) { health = false }
}

/** EM-23: « Revoir l'assistant eMule » from eMule › Outils (OA-62): the eMule step alone. */
@Composable
fun EmuleOnboardingDialog(vm: MainViewModel, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) { EmuleStep(vm) }
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    Button(close) { Text("Terminé") }
                }
            }
        }
    }
}
