package fr.lillite.partage.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.BtAddPreset
import fr.lillite.partage.bittorrent.BtOrganizeSettings
import fr.lillite.partage.bittorrent.EndAction
import fr.lillite.partage.bittorrent.FakeCheck
import fr.lillite.partage.bittorrent.StopCondition
import fr.lillite.partage.bittorrent.TorrentPreview
import fr.lillite.partage.i18n.appText

/* Lot 3a on the add window: presets (LC-13), probable fakes (LC-12), stop and end of this torrent (LC-8, LC-11). */

/** LC-13: one chip per preset; a tap fills the window. */
@Composable
internal fun AddPresets(org: BtOrganizeSettings, apply: (BtAddPreset) -> Unit) {
    if (org.presets.isEmpty()) return
    Column(Modifier.padding(top = 8.dp)) {
        Text(appText(R.string.bt_addtorrentorganize_prereglages), style = MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            org.presets.forEach { p -> AssistChip(onClick = { apply(p) }, label = { Text(p.name) }) }
        }
    }
}

/** LC-12: the warnings of [FakeCheck], read aloud by TalkBack as they appear. */
@Composable
internal fun AddFakeWarnings(org: BtOrganizeSettings, preview: TorrentPreview?) {
    if (!org.fakeWarnings || preview == null) return
    val warnings = remember(preview.id) { FakeCheck.check(preview.name, preview.files.filter { !it.padding }.map { it.path to it.size }) }
    if (warnings.isEmpty()) return
    Column(Modifier.padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
        warnings.forEach { w ->
            Text(
                (if (w.danger) appText(R.string.bt_addtorrentorganize_attention) else appText(R.string.bt_addtorrentorganize_verifier)) + w.text,
                color = if (w.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** LC-8, LC-11: this torrent's stop and end, « réglage général » by default. */
@Composable
internal fun AddStopAndEnd(stop: StopCondition?, setStop: (StopCondition?) -> Unit, end: EndAction?, setEnd: (EndAction?) -> Unit) {
    OrgChoice(appText(R.string.bt_addtorrentorganize_arret_automatique), listOf<StopCondition?>(null) + StopCondition.entries, stop, { it?.label ?: appText(R.string.bt_addtorrentorganize_reglage_general) }, setStop)
    OrgChoice(appText(R.string.bt_addtorrentorganize_fin), listOf<EndAction?>(null) + EndAction.entries, end, { it?.label ?: appText(R.string.bt_addtorrentorganize_reglage_general) }, setEnd)
}
