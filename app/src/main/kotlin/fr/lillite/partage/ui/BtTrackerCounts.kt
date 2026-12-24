package fr.lillite.partage.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.bittorrent.TrackerCounts
import fr.lillite.partage.bittorrent.TrackerRow
import fr.lillite.partage.i18n.appText
import java.text.DateFormat
import java.util.Date

/** LD-2: what the trackers say of the swarm, in the trackers tab of a torrent. */
object BtTrackerCounts {
    private fun counts(rows: List<TrackerRow>) = TrackerCounts.of(rows.map { TrackerCounts(it.complete, it.incomplete, it.downloaded) })

    private fun text(c: TrackerCounts): String = listOfNotNull(
        c.complete.takeIf { it >= 0 }?.let { appText(R.string.bt_bttrackercounts_sources_completes, it) },
        c.incomplete.takeIf { it >= 0 }?.let { appText(R.string.bt_bttrackercounts_telechargement, it) },
        c.downloaded.takeIf { it >= 0 }?.let { appText(R.string.bt_bttrackercounts_telecharge_fois, it) },
    ).joinToString(" · ")

    /** The best counts over every tracker, above the list. */
    @Composable
    fun Summary(rows: List<TrackerRow>) {
        val c = counts(rows) ?: return
        Text(appText(R.string.bt_bttrackercounts_selon_trackers, text(c)), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
    }

    /** The counts and the last answer of one tracker. */
    @Composable
    fun Line(tr: TrackerRow) {
        val parts = listOfNotNull(
            counts(listOf(tr))?.let { text(it) }?.ifBlank { null },
            tr.lastReplyAt.takeIf { it > 0 }?.let { appText(R.string.bt_bttrackercounts_derniere_reponse) + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it)) },
        )
        if (parts.isNotEmpty()) Text(parts.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
