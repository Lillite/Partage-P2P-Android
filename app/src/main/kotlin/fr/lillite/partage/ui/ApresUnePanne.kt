package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.ResumeReport
import fr.lillite.partage.core.net.NoInternet
import fr.lillite.partage.health.ResumeNotice
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.networks.InternetWatch
import kotlinx.coroutines.delay

/** PN-23, PN-29: at the top of the Accueil, only when there is something to say. */
@Composable
fun AfterFailureCards(vm: MainViewModel) {
    val internet by vm.internet.state.collectAsState()
    val report by vm.resumeNotice.report.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            vm.resumeNotice.look()
            delay(3_000)
        }
    }
    internet?.let { NoInternetCard(it) }
    report?.let { ResumeCard(it, vm.resumeNotice::seen) }
}

@Composable
fun NoInternetCard(state: NoInternet) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth().testTag("sans-internet"), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 4.dp)) {
            Text(appText(R.string.prot_sans_internet), style = MaterialTheme.typography.titleSmall)
            Text(appText(if (state == NoInternet.LOGIN) R.string.prot_page_connexion_texte else R.string.prot_sans_internet_texte), style = MaterialTheme.typography.bodySmall)
            FlowRow {
                TextButton({ InternetWatch.openLogin(ctx) }) { Text(appText(R.string.prot_page_connexion)) }
                TextButton({ InternetWatch.openWifi(ctx) }) { Text(appText(R.string.prot_reglages_wifi)) }
            }
        }
    }
}

@Composable
fun ResumeCard(report: ResumeReport, seen: () -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("apres-panne")) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 14.dp, bottom = 4.dp)) {
            Text(ResumeNotice.text(report), style = MaterialTheme.typography.bodyMedium)
            TextButton(seen) { Text(appText(R.string.panne_restauration_vu)) }
        }
    }
}
