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
import fr.lillite.partage.R
import fr.lillite.partage.i18n.appText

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
    StepText(appText(R.string.em_emuleonboarding_emule_vieux_reseau))
    StepText(appText(R.string.em_emuleonboarding_tout_deja_regle))
    StepText(appText(R.string.em_emuleonboarding_peux_telecharger_tout))
    val choice = remember(e.profile, e.profileAuto) { vm.emuleAutoChoice() }
    val profile = fr.lillite.partage.EmuleProfile.of(e.profile)
    Text(if (e.profileAuto) appText(R.string.em_emuleonboarding_profil_automatique, profile.shownLabel) else appText(R.string.em_emuleonboarding_profil, profile.shownLabel), fontWeight = FontWeight.SemiBold)
    Text(if (e.profileAuto) choice.shownReason else profile.shownHelp, style = MaterialTheme.typography.bodySmall)
    TextButton({ profiles = true }) { Text(appText(R.string.em_emuleonboarding_choisir_autre_profil)) }
    // EM-21: live lines, with the plain words of the health check
    Text(appText(R.string.em_emuleonboarding_direct), fontWeight = FontWeight.SemiBold)
    Text(if (st.knownServers > 0) appText(R.string.em_emuleonboarding_liste_serveurs_chargee, st.knownServers) else appText(R.string.em_emuleonboarding_liste_serveurs_chargement), style = MaterialTheme.typography.bodySmall)
    if (s.ed2k) Text(
        st.server?.let { appText(R.string.em_emuleonboarding_connecte, it.server.name) }
            ?: st.connecting?.let { appText(R.string.em_emuleserverstab_connexion2, it.name) }
            ?: if (st.running) appText(R.string.em_emuleonboarding_recherche_serveur) else appText(R.string.em_emuleonboarding_emule_demarre),
        style = MaterialTheme.typography.bodySmall,
    )
    if (s.kad) {
        Text(
            st.kad?.let { appText(R.string.em_emuleonboarding_kad_contacts, it.contacts) + if (it.firewalled) appText(R.string.em_emuleonboarding_derriere_pare_feu) else appText(R.string.em_emuleonboarding_ouvert) }
                ?: appText(R.string.em_emuleonboarding_kad_demarre),
            style = MaterialTheme.typography.bodySmall,
        )
    }
    st.server?.let { srv ->
        Text(if (srv.highId) appText(R.string.em_emuleserverstab_haute) else appText(R.string.em_emuleonboarding_basse), fontWeight = FontWeight.SemiBold)
        Text(
            if (srv.highId) fr.lillite.partage.ed2k.EmuleHealth.HIGH_ID
            else fr.lillite.partage.ed2k.EmuleHealth.LOW_ID + if (link == fr.lillite.partage.Link.MOBILE) " " + fr.lillite.partage.ed2k.EmuleHealth.CGNAT else "",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    TextButton({ health = true }) { Text(appText(R.string.em_emuleonboarding_voir_etat_complet)) }
    // EM-22: on by default (maintainer's rule: everything at full)
    StepSwitch(
        appText(R.string.em_emuleonboarding_emule_aussi_donnees),
        appText(R.string.em_emuleonboarding_consomme_forfait_operateur),
        e.onMobile,
    ) { v -> vm.updateEmule { it.copy(onMobile = v) } }
    if (profiles) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { profiles = false },
            title = { Text(appText(R.string.em_emuleonboarding_profil_emule)) },
            text = {
                Column {
                    TextButton({ vm.applyEmuleAuto(); profiles = false }) { Text(appText(R.string.em_emuleonboarding_automatique_conseille) + choice.profile.shownLabel) }
                    fr.lillite.partage.EmuleProfile.entries.forEach { p -> TextButton({ vm.applyEmuleProfile(p); profiles = false }) { Text(p.shownLabel) } }
                }
            },
            confirmButton = { TextButton({ profiles = false }) { Text(appText(R.string.em_emuledownloads_fermer)) } },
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
                    Button(close) { Text(appText(R.string.em_emuledownloads_termine2)) }
                }
            }
        }
    }
}
