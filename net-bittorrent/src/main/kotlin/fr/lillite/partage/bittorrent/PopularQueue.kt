package fr.lillite.partage.bittorrent

import kotlinx.coroutines.channels.Channel
import java.util.TreeSet

/**
 * RS-11: info-hashes waiting for work (metadata of the DHT index, BEP 33 scrapes), the most seen
 * first. A hash gains a point each time it is seen again (sampled by another node, asked about
 * by another user), which costs no request; among equals the newest goes first, since a hash
 * just seen is the likeliest to have peers right now. When full, the least seen and oldest goes.
 * With [popularFirst] off the order is plain first in, first out (the bench compares both).
 */
class PopularQueue(private val capacity: Int = 1000, private val popularFirst: Boolean = true) {
    private class Item(val hash: String, val tie: Long) {
        var score = 0
    }

    private val items = HashMap<String, Item>()
    private val order = TreeSet<Item>(compareByDescending<Item> { it.score }.thenBy { it.tie }.thenBy { it.hash })
    private var counter = 0L
    private val tokens = Channel<Unit>(Channel.UNLIMITED)

    val size: Int @Synchronized get() = items.size

    @Synchronized operator fun contains(hash: String) = hash in items

    /** Queues [hash] with a starting [score]; false if it was already queued. */
    @Synchronized
    fun offer(hash: String, score: Int = 0): Boolean {
        if (hash in items) return false
        // Full: the least seen and oldest goes (in arrival order, the oldest, like the old queue).
        val evicted = if (items.size < capacity) null else (if (popularFirst) order.pollLast() else order.pollFirst())
        evicted?.let { items.remove(it.hash) }
        counter++
        val item = Item(hash, if (popularFirst) -counter else counter).also { it.score = if (popularFirst) score else 0 }
        items[hash] = item
        order.add(item)
        // One wake-up token per waiting hash: none more when one was pushed out for it.
        if (evicted == null) tokens.trySend(Unit)
        return true
    }

    /** One more sighting of a queued hash; false if it is not queued. */
    @Synchronized
    fun bump(hash: String, by: Int = 1): Boolean {
        val item = items[hash] ?: return false
        if (!popularFirst) return true
        order.remove(item)
        item.score += by
        order.add(item)
        return true
    }

    /** Score of the hash [poll] gave last (the scraper tells a search's hashes from the others). */
    @Volatile var lastScore = 0
        private set

    @Synchronized
    fun poll(): String? = order.pollFirst()?.also {
        items.remove(it.hash)
        lastScore = it.score
    }?.hash

    /** Waits for the next hash; null once [close]d. */
    suspend fun receive(): String? {
        while (true) {
            poll()?.let { h ->
                tokens.tryReceive() // the token of that hash, so tokens never pile up
                return h
            }
            if (tokens.receiveCatching().isFailure) return null
        }
    }

    fun close() {
        tokens.close()
    }
}
