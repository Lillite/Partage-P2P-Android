package fr.lillite.partage.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.search.ResultSort

/** Marks of a file already here (CF-38): « Masquer ce que j'ai déjà » hides these results. */
internal val OWNED = setOf(HitMark.SHARED, HitMark.DOWNLOADING, HitMark.DOWNLOADED, HitMark.DELETED)

/** The list as shown: what is already here hidden when asked (CF-38), then in the chosen order (CF-37). */
internal fun shownHits(hits: List<MergedHit>, sort: ResultSort, hideOwned: Boolean): List<MergedHit> =
    sort.apply(if (hideOwned) hits.filter { h -> h.check.marks.none { it in OWNED } } else hits)

/**
 * The list as shown, the same as [shownHits] after the release filter [keeps], worked out off the
 * main thread (PF-C13): with hundreds of results arriving in bursts, filtering, sorting and
 * reading every name on the main thread made the screen stutter. [filter] is the release filter
 * in force ([keeps] tests it), or null. The list of the moment stays
 * on screen while the next one is worked out; a new search ([search]) starts from its own list,
 * worked out at once while it is still small, so no other search's rows ever show. The release
 * names are read there too (Classifier keeps them), so the rows find them ready. [onShown] gets
 * each list there, before it is shown (PF-C16).
 */
@Composable
internal fun rememberShownHits(
    search: Any,
    hits: List<MergedHit>,
    filter: Any?,
    keeps: ((MergedHit) -> Boolean)?,
    sort: ResultSort,
    hideOwned: Boolean,
    onShown: ((List<MergedHit>) -> Unit)? = null,
): List<MergedHit> {
    var shown by remember(search) { mutableStateOf(showHits(hits, keeps, sort, hideOwned, names = false).also { onShown?.invoke(it) }) }
    LaunchedEffect(search, hits, filter, sort, hideOwned) {
        // PF-C16: [onShown] notes what it needs of the new list there too, before it is shown
        shown = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { showHits(hits, keeps, sort, hideOwned, names = true).also { onShown?.invoke(it) } }
    }
    return shown
}

/** [shownHits] after the release filter; with [names], every name is read once for the rows. */
internal fun showHits(hits: List<MergedHit>, keeps: ((MergedHit) -> Boolean)?, sort: ResultSort, hideOwned: Boolean, names: Boolean): List<MergedHit> {
    val list = shownHits(if (keeps == null) hits else hits.filter(keeps), sort, hideOwned)
    if (names) for (h in list) Classifier.classify(h.title)
    return list
}
