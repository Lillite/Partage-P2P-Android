package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.UploadInfo
import fr.lillite.partage.ed2k.WaitingInfo
import fr.lillite.partage.i18n.appText

/** The clients being served; several may carry the same nickname (PN-32). */
internal fun LazyListScope.uploadRows(uploads: List<UploadInfo>, flag: (String?) -> String) {
    itemsByKey(uploads, key = { "u" + it.client }) { u ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text(u.file, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                appText(R.string.em_emulesharingtabs_credits, flag(u.country), u.client, u.software, Format.rate(u.rate), Format.size(u.sent), duration((System.currentTimeMillis() - u.since) / 1000), "%.1f".format(u.credit)) +
                    (u.remainingSec?.let { appText(R.string.em_emulesharingtabs_fin_session, duration(it)) } ?: "") +
                    (u.reason?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
    }
}

/** Our waiting queue, same rule. */
internal fun LazyListScope.waitingRows(queue: List<WaitingInfo>, flag: (String?) -> String) {
    itemsByKey(queue, key = { "q" + it.client }) { w ->
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            Text("${w.rank}. ${w.file}", maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                appText(R.string.em_emulesharingtabs_attend_depuis_score, flag(w.country), w.client, w.software, duration(w.waitingSec), Format.count(w.score)) +
                    (if (w.lowId) appText(R.string.em_emulesharingtabs_basse) else "") + (w.note?.let { " · $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
    }
}

private fun duration(sec: Long): String = when {
    sec < 60 -> "$sec s"
    sec < 3600 -> appText(R.string.em_emuledownloads_min, sec / 60)
    else -> appText(R.string.em_emulesharingtabs_min, sec / 3600, (sec % 3600) / 60)
}
