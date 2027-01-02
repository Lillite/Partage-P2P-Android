package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.FeedCheck
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.feed.FeedSourceInfo
import fr.lillite.partage.i18n.appPlural
import fr.lillite.partage.i18n.appText

/** FX-28: under the error of a feed whose site wants a check: opens the site in the app's page. */
@Composable
internal fun FeedVerifyButton(vm: MainViewModel, source: FeedSourceInfo) {
    val reading by vm.feedChecks.reading.collectAsState()
    val check = remember(source) { FeedCheck.of(listOf(source)).firstOrNull() } ?: return
    if (source.id !in reading && !vm.feedChecks.waits(source.id)) return
    if (source.id in reading) {
        Text(appText(R.string.flux_verif_lecture), Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val label = appText(R.string.flux_verif_faire_pour, source.name)
    OutlinedButton({ vm.verifyFeeds(listOf(check)) }, Modifier.named(label)) { Text(appText(R.string.flux_verif_faire)) }
}

/** FX-30: several sites wait for a check: all of them, one after the other. */
@Composable
internal fun FeedVerifyAll(vm: MainViewModel, sources: List<FeedSourceInfo>) {
    val reading by vm.feedChecks.reading.collectAsState()
    val checks = remember(sources, reading) { FeedCheck.of(sources.filter { it.id !in reading && vm.feedChecks.waits(it.id) }) }
    if (checks.size < 2) return
    OutlinedButton({ vm.verifyFeeds(checks) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Text(appPlural(R.plurals.flux_verif_toutes, checks.size))
    }
}

/** FX-30: in the page of a check, the site's place in the series and « Passer ce site ». */
@Composable
internal fun FeedCheckStep(vm: MainViewModel) {
    val step by vm.feedChecks.step.collectAsState()
    val s = step?.takeIf { it.total > 1 } ?: return
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(appText(R.string.flux_verif_etape, s.number, s.total, s.check.name), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        TextButton({ vm.skipVerification(s.check) }) { Text(appText(R.string.flux_verif_passer)) }
    }
}
