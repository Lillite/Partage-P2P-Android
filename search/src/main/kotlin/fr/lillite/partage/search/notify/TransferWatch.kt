package fr.lillite.partage.search.notify

/**
 * LE-46: turns successive looks at the transfer list into events: a new transfer is « added »,
 * one that reaches the end « finished », one that falls in error « error », each once. The first
 * look only learns what is there, so that starting the app sends nothing.
 */
class TransferWatch {
    /** What the watch needs of a transfer. */
    data class Seen(val key: String, val name: String, val done: Boolean, val error: Boolean)

    private var known: Map<String, Seen>? = null

    fun update(now: List<Seen>, at: Long = System.currentTimeMillis()): List<NotifyEvent> {
        val before = known
        known = now.associateBy { it.key }
        if (before == null) return emptyList()
        return now.flatMap { t ->
            val was = before[t.key]
            listOfNotNull(
                NotifyEvent(NotifyKind.ADDED, t.name, at = at).takeIf { was == null },
                NotifyEvent(NotifyKind.FINISHED, t.name, at = at).takeIf { t.done && was != null && !was.done },
                NotifyEvent(NotifyKind.ERROR, t.name, at = at).takeIf { t.error && was?.error != true },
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
