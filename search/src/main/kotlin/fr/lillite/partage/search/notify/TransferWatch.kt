package fr.lillite.partage.search.notify

/**
 * LE-46: turns successive looks at the transfer list into events: a new transfer is « added »,
 * one that reaches the end « finished », one that falls in error « error », each once. The first
 * look only learns what is there, so that starting the app sends nothing. A state that
 * says nothing of the files ([Seen.unsure]) keeps what was known: a complete transfer checked again,
 * waiting or in error is not finished a second time.
 */
class TransferWatch {
    /** What the watch needs of a transfer. [unsure]: checking, waiting, paused or in error, its files may be whole or not. */
    data class Seen(val key: String, val name: String, val done: Boolean, val error: Boolean, val unsure: Boolean = false)

    /** As last seen; « unsure » only for one that was there before the start and was never seen otherwise. */
    private var known: Map<String, Seen>? = null

    /** [learning]: the lists are still being read after a start, what appears in them was already there. */
    fun update(now: List<Seen>, at: Long = System.currentTimeMillis(), learning: Boolean = false): List<NotifyEvent> {
        val before = known
        known = now.associate { t ->
            val was = before?.get(t.key)
            t.key to when {
                !t.unsure -> t
                was != null -> was.copy(name = t.name, error = t.error)
                else -> t.copy(unsure = before == null || learning)
            }
        }
        if (before == null) return emptyList()
        return now.flatMap { t ->
            val was = before[t.key]
            listOfNotNull(
                NotifyEvent(NotifyKind.ADDED, t.name, at = at).takeIf { was == null && !learning },
                NotifyEvent(NotifyKind.FINISHED, t.name, at = at).takeIf { t.done && !t.unsure && was != null && !was.done && !was.unsure },
                NotifyEvent(NotifyKind.ERROR, t.name, at = at).takeIf { t.error && was?.error != true && !(was == null && learning) },
            )
        }
    }
}

/**
 * LE-46: a state that goes bad and comes back (disk space, a torrent's trackers) is said once
 * when it goes bad, then again only after it came back.
 */
class OnceUntilBack<K> {
    private val bad = HashSet<K>()

    /** True the first time [key] is seen bad since it was last fine. */
    fun bad(key: K, isBad: Boolean): Boolean = if (isBad) bad.add(key) else {
        bad.remove(key)
        false
    }

    /** Keys no longer watched are forgotten. */
    fun keep(keys: Set<K>) = bad.retainAll(keys)
}
