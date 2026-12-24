package fr.lillite.partage.player

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.media.PlayerGestures
import fr.lillite.partage.core.media.ResumeBook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** LG-5: « Reprendre » in « Mes fichiers »: the films and songs left in the middle, the latest first. */
@Composable
fun ResumeRow(vm: MainViewModel, reload: Int) {
    val context = LocalContext.current
    val entries by produceState(emptyList<ResumeBook.Entry>(), reload) {
        value = withContext(Dispatchers.IO) { ResumeStore.of(context).recent().filter(::reachable) }
    }
    if (entries.isEmpty()) return
    Column(Modifier.padding(horizontal = 12.dp).testTag("reprendre")) {
        Text(stringResource(R.string.lecteur_reprendre), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            entries.forEach { e ->
                AssistChip(
                    onClick = { open(vm, e) },
                    label = {
                        Text(
                            e.title + "  " + PlayerGestures.clock(e.positionMs) + if (e.durationMs > 0) " / " + PlayerGestures.clock(e.durationMs) else "",
                            Modifier.width(220.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
}

/** A torrent file opens again through its torrent (finished or not); another file when it is still there. */
private fun reachable(e: ResumeBook.Entry): Boolean = e.key.startsWith("bt:") || File(e.source).isFile

private fun open(vm: MainViewModel, e: ResumeBook.Entry) {
    val bt = Regex("^bt:([0-9a-f]+):(\\d+)$").find(e.key)
    if (bt != null) vm.play(bt.groupValues[1], bt.groupValues[2].toInt(), e.source)
    else vm.playFile(File(e.source), e.key)
}
