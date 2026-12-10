package fr.lillite.partage.ui

import fr.lillite.partage.core.HitMark
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.search.ResultSort

/** Marks of a file already here (CF-38): « Masquer ce que j'ai déjà » hides these results. */
internal val OWNED = setOf(HitMark.SHARED, HitMark.DOWNLOADING, HitMark.DOWNLOADED, HitMark.DELETED)

/** The list as shown: what is already here hidden when asked (CF-38), then in the chosen order (CF-37). */
internal fun shownHits(hits: List<MergedHit>, sort: ResultSort, hideOwned: Boolean): List<MergedHit> =
    sort.apply(if (hideOwned) hits.filter { h -> h.check.marks.none { it in OWNED } } else hits)
