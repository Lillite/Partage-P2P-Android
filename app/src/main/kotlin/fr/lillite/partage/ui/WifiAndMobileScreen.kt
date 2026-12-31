package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.UserSettings
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.net.PathGain
import fr.lillite.partage.core.net.SecondPathHold
import fr.lillite.partage.core.net.SecondPathState
import fr.lillite.partage.i18n.appText

/** VT-T15: Réglages › Wi-Fi et données mobiles ensemble. */
@Composable
fun WifiAndMobileScreen(vm: MainViewModel) {
    val s by vm.settings.collectAsState()
    val state by vm.engines.wifiAndMobile.state.collectAsState()
    WifiAndMobilePage(s, state, vm::update, { vm.engines.wifiAndMobile.measure() }, { vm.engines.wifiAndMobile.stopMeasure() })
}

/** The page itself, from a state: shown by the tests without a phone on two networks. */
@Composable
internal fun WifiAndMobilePage(s: UserSettings, state: SecondPathState, update: ((UserSettings) -> UserSettings) -> Unit, measure: () -> Unit, stop: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("wifi-et-mobile"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth().switchRow(s.wifiAndMobile) { v -> update { it.copy(wifiAndMobile = v) } },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.mm_bouton), style = MaterialTheme.typography.bodyLarge)
                Small(appText(R.string.mm_bouton_aide))
            }
            Switch(s.wifiAndMobile, null, RowControl)
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(holdText(state.hold), Modifier.testTag("wifi-et-mobile-etat"), style = MaterialTheme.typography.titleMedium)
                if (s.wifiAndMobile) Text(appText(R.string.mm_debits, Format.rate(state.wifiRate), Format.rate(state.mobileRate)))
                Text(appText(R.string.mm_utilise, Format.size(state.used.dayBytes), Format.size(state.used.monthBytes)))
            }
        }
        Text(appText(R.string.mm_limites), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LimitField(appText(R.string.mm_limite_jour), s.mobileBesideDayGo, "limite-jour", Modifier.weight(1f)) { v -> update { it.copy(mobileBesideDayGo = v) } }
            LimitField(appText(R.string.mm_limite_mois), s.mobileBesideMonthGo, "limite-mois", Modifier.weight(1f)) { v -> update { it.copy(mobileBesideMonthGo = v) } }
        }
        Small(appText(R.string.mm_limites_aide))
        Text(appText(R.string.mm_gain), style = MaterialTheme.typography.titleMedium)
        Small(appText(R.string.mm_gain_aide))
        gainText(state.gain)?.let { Text(it, Modifier.testTag("wifi-et-mobile-gain")) }
        if (state.gain is PathGain.State.Running) {
            OutlinedButton(stop) { Text(appText(R.string.mm_gain_arreter)) }
        } else {
            OutlinedButton(measure, enabled = state.hold == null || state.hold == SecondPathHold.NO_MOBILE) { Text(appText(R.string.mm_gain)) }
        }
        Small(appText(R.string.mm_regles))
    }
}

@Composable
private fun Small(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Whole gigabytes; an empty field changes nothing, so a limit is never lifted by erasing it. */
@Composable
private fun LimitField(label: String, value: Int, tag: String, modifier: Modifier, set: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf(value.toString()) }
    OutlinedTextField(
        text,
        { typed ->
            text = typed.filter { it.isDigit() }.take(MAX_DIGITS)
            text.toIntOrNull()?.let(set)
        },
        modifier.testTag(tag),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )
}

/** E1: one sentence, with the exact reason when the mobile network is not used. */
internal fun holdText(hold: SecondPathHold?): String = appText(if (hold == null) R.string.mm_etat_actif else HOLD_TEXTS.getValue(hold))

private val HOLD_TEXTS = mapOf(
    SecondPathHold.OFF to R.string.mm_etat_eteint,
    SecondPathHold.KILL_SWITCH to R.string.mm_etat_coupure,
    SecondPathHold.VPN to R.string.mm_etat_vpn,
    SecondPathHold.WIFI_ONLY to R.string.mm_etat_wifi_seul,
    SecondPathHold.OWN_ROUTE to R.string.mm_etat_route,
    SecondPathHold.NO_WIFI to R.string.mm_etat_pas_wifi,
    SecondPathHold.ROAMING to R.string.mm_etat_itinerance,
    SecondPathHold.DAY_LIMIT to R.string.mm_etat_jour,
    SecondPathHold.MONTH_LIMIT to R.string.mm_etat_mois,
    SecondPathHold.HOT to R.string.mm_etat_chaud,
    SecondPathHold.BATTERY to R.string.mm_etat_batterie,
    SecondPathHold.RESTING to R.string.mm_etat_repos,
    SecondPathHold.DATA_SAVER to R.string.mm_etat_economiseur,
    SecondPathHold.NOTHING to R.string.mm_etat_rien,
    SecondPathHold.NO_MOBILE to R.string.mm_etat_attente,
)

/** E3: the measure under way or its result, said as it is when nothing was gained. */
internal fun gainText(gain: PathGain.State): String? = when (gain) {
    PathGain.State.Idle -> null

    is PathGain.State.Running -> appText(if (gain.both) R.string.mm_gain_deux else R.string.mm_gain_wifi, (gain.leftMs + 999) / 1000)

    is PathGain.State.Stopped -> gain.why?.let { appText(R.string.mm_gain_interrompu, holdText(it)) } ?: appText(R.string.mm_gain_peu)

    is PathGain.State.Done -> {
        val figures = appText(R.string.mm_gain_chiffres, Format.rate(gain.wifiRate), Format.rate(gain.bothRate), Format.rate(gain.mobileRate))
        val percent = gain.gain
        when {
            percent == null -> figures
            percent >= CLEAR_GAIN -> figures + " " + appText(R.string.mm_gain_oui, percent)
            else -> figures + " " + appText(R.string.mm_gain_non)
        }
    }
}

private const val MAX_DIGITS = 5

/** Under 10 %, the difference between two minutes of download says nothing. */
private const val CLEAR_GAIN = 10
