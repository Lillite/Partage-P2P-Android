package fr.lillite.partage.ed2k

/**
 * One origin's part in the sources of eMule downloads (BD-13): [found], of which [reached] answered since the
 * app started; [alone] of the found and [aloneReached] of the reached were told by this origin only.
 */
data class SourceTally(val origin: SourceOrigin, val found: Int, val reached: Int, val alone: Int, val aloneReached: Int) {
    companion object {
        /** Per origin, those with at least one source; a source found several ways counts for each, one of several files once. */
        fun of(sources: Collection<SourceInfo>): List<SourceTally> {
            val people = sources.groupBy { it.address to it.port }.values.map { same -> same.flatMap { it.origins }.toSet() to same.any { it.reached } }
            return SourceOrigin.entries.mapNotNull { o ->
                val his = people.filter { o in it.first }
                if (his.isEmpty()) return@mapNotNull null
                val alone = his.filter { it.first.size == 1 }
                SourceTally(o, his.size, his.count { it.second }, alone.size, alone.count { it.second })
            }
        }
    }
}
