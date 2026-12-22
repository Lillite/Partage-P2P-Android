package fr.lillite.partage.bittorrent.vuze

/**
 * The routing table: one bucket per number of leading bits shared with our id, [k] live contacts
 * each (K = 20, as DHTControl) and [replacements] waiting (5) to take the place of one that stops
 * answering. Thread-safe.
 */
class VuzeTable(private val self: ByteArray, private val k: Int = K, private val replacements: Int = REPLACEMENTS) {
    private class Entry(val contact: VuzeContact, var lastSeen: Long, var failures: Int = 0)

    private val buckets = Array(VuzeIds.SIZE * 8 + 1) { ArrayList<Entry>() }
    private val waiting = Array(VuzeIds.SIZE * 8 + 1) { ArrayList<Entry>() }

    private fun bucketOf(id: ByteArray) = VuzeIds.sharedBits(self, id).coerceAtMost(VuzeIds.SIZE * 8)

    /** A contact that answered or asked: moved to the end of its bucket, or added, or kept waiting. */
    @Synchronized
    fun seen(c: VuzeContact, now: Long) {
        if (c.id.contentEquals(self)) return
        val b = bucketOf(c.id)
        val live = buckets[b]
        live.firstOrNull { it.contact.address == c.address }?.let { e ->
            live.remove(e)
            live += Entry(c, now)
            return
        }
        if (live.size < k) {
            live += Entry(c, now)
            waiting[b].removeAll { it.contact.address == c.address }
            return
        }
        val w = waiting[b]
        w.removeAll { it.contact.address == c.address }
        w += Entry(c, now)
        if (w.size > replacements) w.removeAt(0)
    }

    /** A contact that did not answer: dropped after [MAX_FAILURES], its place taken by the newest waiting one. */
    @Synchronized
    fun failed(c: VuzeContact) {
        val b = bucketOf(c.id)
        val e = buckets[b].firstOrNull { it.contact.address == c.address } ?: return
        e.failures++
        if (e.failures < MAX_FAILURES) return
        buckets[b].remove(e)
        waiting[b].removeLastOrNull()?.let { buckets[b] += it }
    }

    /** The [n] known contacts closest to [target], closest first. */
    @Synchronized
    fun closest(target: ByteArray, n: Int = k, except: (VuzeContact) -> Boolean = { false }): List<VuzeContact> =
        buckets.asSequence().flatten().map { it.contact }.filterNot(except)
            .sortedWith { a, b -> VuzeIds.closer(target, a.id, b.id) }.take(n).toList()

    @Synchronized
    fun size(): Int = buckets.sumOf { it.size }

    /** Contacts not heard of since [before] (to be pinged, then dropped if silent). */
    @Synchronized
    fun stale(before: Long): List<VuzeContact> = buckets.flatMap { b -> b.filter { it.lastSeen < before }.map { it.contact } }

    /** Every live contact (saved between runs, like libtorrent's DHT state). */
    @Synchronized
    fun all(): List<VuzeContact> = buckets.flatMap { b -> b.map { it.contact } }

    companion object {
        const val K = 20
        const val REPLACEMENTS = 5
        const val MAX_FAILURES = 3
    }
}
