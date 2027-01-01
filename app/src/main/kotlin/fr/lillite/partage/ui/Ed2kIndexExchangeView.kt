package fr.lillite.partage.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.core.Format
import fr.lillite.partage.ed2k.DirectoryEntry
import fr.lillite.partage.ed2k.Ed2kIndexPull
import fr.lillite.partage.ed2k.Ed2kIndexPulls
import fr.lillite.partage.i18n.appText

/**
 * RS-143, part 2: on a member's card, receiving the public part of their eMule index (only when
 * they share it), where it is and how it ended. Nothing starts without the user's press.
 */
@Composable
internal fun Ed2kPullSection(vm: MainViewModel, m: DirectoryEntry) {
    val pull by vm.ed2kPull.collectAsState()
    val settings by vm.settings.collectAsState()
    val mine = pull?.takeIf { it.member == m.userHash }
    // without the local index nothing received could be kept: no button
    val can = m.ed2kEntries > 0 && settings.emule.localIndex
    if (!can && mine == null) return
    Column {
        if (mine != null && !mine.progress.done) {
            Text(appText(R.string.index_emule_echange_en_cours, num(mine.progress.received), num(mine.progress.added)), style = MaterialTheme.typography.bodySmall)
            TextButton({ vm.stopEd2kPull() }, Modifier.testTag("annuaire-index-emule-arreter")) { Text(appText(R.string.index_emule_echange_arreter)) }
            return@Column
        }
        mine?.let { Text(pullEnd(it), style = MaterialTheme.typography.bodySmall) }
        if (can) {
            TextButton({ vm.pullEd2kIndex(m) }, Modifier.testTag("annuaire-index-emule-recevoir")) {
                Text(appText(R.string.index_emule_echange_recevoir, num(m.ed2kEntries)))
            }
            Text(appText(R.string.index_emule_echange_recevoir_aide), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** How a pull ended, in words. */
internal fun pullEnd(v: Ed2kIndexPulls.View): String {
    val p = v.progress
    val error = p.error
    val received = num(p.received)
    val added = num(p.added)
    return when {
        v.stopped -> appText(R.string.index_emule_echange_arrete, received, added)
        p.complete -> appText(R.string.index_emule_echange_fini, received, added)
        error == null -> appText(R.string.index_emule_echange_limite, num(Ed2kIndexPull.MAX_FILES), received, added)
        else -> appText(R.string.index_emule_echange_echec, why(error), received, added)
    }
}

private fun why(error: String): String = when (error) {
    Ed2kIndexPull.ERROR_SILENT -> appText(R.string.index_emule_echange_muet)
    Ed2kIndexPull.ERROR_MALFORMED -> appText(R.string.index_emule_echange_illisible)
    Ed2kIndexPull.ERROR_NO_INDEX -> appText(R.string.index_emule_echange_sans_index)
    else -> error
}

private fun num(n: Int): String = Format.count(n.toLong())
