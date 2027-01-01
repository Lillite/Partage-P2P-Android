package fr.lillite.partage.bittorrent.mutable

import fr.lillite.partage.bittorrent.DhtNode
import fr.lillite.partage.bittorrent.ScrapeLookup
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A BEP 44 item as its publisher signed it: the bencoded [value], its sequence number and the 64-byte signature. */
class SignedItem(val value: ByteArray, val seq: Long, val signature: ByteArray)

/** What a node answered to a « get » or a « put »: [token] to write there, [seq] of the item it keeps (null: none). */
class KeepAnswer(val nodes: List<DhtNode> = emptyList(), val token: ByteArray? = null, val seq: Long? = null, val refused: Boolean = false)

/** What keeping a link alive did: the nodes that hold its item now, and how many of them took it from us. */
data class KeepResult(val holders: Int, val written: Int)

/**
 * LF-27: keeps the item of a followed link alive in the DHT (BEP 44, « Expiration »). A signed item
 * needs no private key to be put again: whoever follows a link repeats the publisher's own
 * signature, so that the link outlives a publisher who is away. One « get » lookup towards the
 * target, then a « put » to the closest nodes; nothing is written when enough nodes hold it.
 */
class MutableKeeper(
    private val get: (node: DhtNode, target: ByteArray, seq: Long) -> Boolean,
    private val put: (node: DhtNode, token: ByteArray, link: MutableLink, item: SignedItem, seq: Long) -> Boolean,
    private val startNodes: (target: ByteArray) -> List<DhtNode>,
    private val questionTimeoutMs: Long = 4_000,
) {
    private val numbers = AtomicLong(SEQ_BASE)
    private val pending = ConcurrentHashMap<Long, (KeepAnswer?) -> Unit>()

    /** Whether a DHT answer is one of ours (the others are pings and scrapes). */
    fun owns(userdata: Long) = pending.containsKey(userdata)

    /** An answer, or null for a node that said nothing. */
    fun onAnswer(userdata: Long, answer: KeepAnswer?) {
        pending.remove(userdata)?.invoke(answer)
    }

    /** Null when no node answered: nothing is known then, and it is tried again later. */
    suspend fun keep(link: MutableLink, item: SignedItem, deadlineMs: Long = 20_000): KeepResult? {
        val target = Bep44.target(link.publicKey, link.salt)
        val answers = lookup(target, deadlineMs)
        if (answers.isEmpty()) return null
        val closest = answers.entries.sortedBy { ScrapeLookup.distanceKey(it.key, target) }
            .filter { it.value.token != null }.take(CLOSEST)
        // a newer version is out: ours is the past, nobody is asked to keep it
        if (answers.values.any { (it.seq ?: -1) > item.seq }) return KeepResult(answers.values.count { (it.seq ?: -1) >= item.seq }, 0)
        val holders = answers.values.count { it.seq == item.seq }
        // BEP 44: no write while more than 8 copies are found and the 8 closest nodes all have it
        if (holders > CLOSEST && closest.all { it.value.seq == item.seq }) return KeepResult(holders, 0)
        val taken = write(link, item, closest.map { it.key to it.value.token!! })
        val others = answers.entries.count { (n, a) -> a.seq == item.seq && closest.none { it.key == n } }
        return KeepResult(others + taken, taken)
    }

    private suspend fun lookup(target: ByteArray, deadlineMs: Long): Map<DhtNode, KeepAnswer> {
        val walk = ScrapeLookup(target)
        walk.add(startNodes(target))
        val answers = LinkedHashMap<DhtNode, KeepAnswer>()
        val round = Round()
        val end = now() + deadlineMs
        try {
            while (!walk.finished() && now() < end) {
                generateSequence { walk.next() }.toList().forEach { n -> round.ask(n) { s -> get(n, target, s) } }
                val (node, a) = round.next() ?: continue
                if (a == null || a.refused) walk.onTimeout(node)
                else {
                    answers[node] = a
                    walk.onAnswer(node, a.nodes, null, null)
                }
            }
        } finally {
            round.forget()
        }
        return answers
    }

    /** How many of [nodes] took the item. */
    private suspend fun write(link: MutableLink, item: SignedItem, nodes: List<Pair<DhtNode, ByteArray>>): Int {
        val round = Round()
        var taken = 0
        try {
            nodes.forEach { (n, token) -> round.ask(n) { s -> put(n, token, link, item, s) } }
            while (round.waiting()) if (round.next()?.second?.refused == false) taken++
        } finally {
            round.forget()
        }
        return taken
    }

    /** Questions sent together and their answers; a node silent for [questionTimeoutMs] is given up (libtorrent waits far longer). */
    private inner class Round {
        private val arrived = Channel<Pair<Long, KeepAnswer?>>(Channel.UNLIMITED)
        private val asked = LinkedHashMap<Long, Pair<DhtNode, Long>>()

        fun waiting() = asked.isNotEmpty()

        fun ask(node: DhtNode, send: (Long) -> Boolean) {
            val s = numbers.getAndIncrement()
            asked[s] = node to now()
            pending[s] = { arrived.trySend(s to it) }
            if (!runCatching { send(s) }.getOrDefault(false)) onAnswer(s, null)
        }

        /** The next node that answered, or that is given up (null answer); null when nothing happened for a moment. */
        suspend fun next(): Pair<DhtNode, KeepAnswer?>? {
            val got = withTimeoutOrNull(LOOK_MS) { arrived.receive() }
            if (got != null) return asked.remove(got.first)?.let { it.first to got.second }
            val late = asked.entries.firstOrNull { now() - it.value.second > questionTimeoutMs } ?: return null
            asked.remove(late.key)
            pending.remove(late.key)
            return late.value.first to null
        }

        fun forget() = asked.keys.forEach { pending.remove(it) }
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        /** BEP 44: an item is kept by the 8 nodes closest to its target. */
        const val CLOSEST = 8

        /** Request numbers between the pings' (from 0) and the scrapes' (from 2^30), below 2^31 as they must be. */
        const val SEQ_BASE = 1L shl 29
        private const val LOOK_MS = 250L

        /** BEP 44: items may expire after 2 hours and should be put again once an hour. */
        const val EVERY_MS = 3_600_000L
    }
}
