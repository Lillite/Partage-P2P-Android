package fr.lillite.partage.bittorrent.vuze

import java.net.InetSocketAddress
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Iterative Kademlia lookups over a [VuzeNode]: [alpha] requests at a time (5, BiglyBT's search
 * concurrency), toward the [k] closest nodes (20), until the k closest have all answered or failed.
 */
class VuzeLookup(private val node: VuzeNode, private val alpha: Int = ALPHA, private val k: Int = VuzeTable.K, private val timeoutMs: Long = VuzeNode.TIMEOUT_MS) {
    /** A node that answered, with the token it gave us for STORE. */
    class Found(val contact: VuzeContact, val token: Int)

    class Result(val closest: List<Found>, val values: List<VuzeValue>, val diversification: Int, val asked: Int)

    private enum class State { WAITING, ASKED, ANSWERED, FAILED }

    private class Candidate(val contact: VuzeContact) {
        var state = State.WAITING
        var token = 0
    }

    fun findNode(target: ByteArray): Result = run(target) { VuzeAsk.FindNode(target) }

    fun findValue(key: ByteArray, max: Int = MAX_VALUES): Result = run(key) { VuzeAsk.FindValue(key, 0, max) }

    private fun run(target: ByteArray, ask: () -> VuzeAsk): Result = Walk(target, ask).also { it.go() }.result()

    /** One iterative lookup: asks the [alpha] closest not yet asked, until no answer can bring a closer node. */
    private inner class Walk(private val target: ByteArray, private val ask: () -> VuzeAsk) {
        private val seen = HashMap<InetSocketAddress, Candidate>()
        private val values = LinkedHashMap<String, VuzeValue>()
        private var diversification = VuzeWire.DIV_NONE
        private val done = LinkedBlockingQueue<Pair<Candidate, VuzeReply?>>()
        private var inFlight = 0
        private var asked = 0

        private fun add(c: VuzeContact) {
            if (c.address != node.external && c.address !in seen && node.reachable(c.address)) seen[c.address] = Candidate(c)
        }

        private fun byDistance(list: Collection<Candidate>) = list.sortedWith { a, b -> VuzeIds.closer(target, a.contact.id, b.contact.id) }

        private fun askMore() {
            val best = byDistance(seen.values.filter { it.state != State.FAILED }).take(k)
            for (c in best.filter { it.state == State.WAITING }.take((alpha - inFlight).coerceAtLeast(0))) {
                c.state = State.ASKED
                inFlight++
                asked++
                node.ask(c.contact.address, ask(), timeoutMs, minOf(c.contact.version, VuzeWire.VERSION)).thenAccept { r -> done.put(c to r) }
            }
        }

        fun go() {
            node.table.closest(target, k).forEach(::add)
            val deadline = node.now() + timeoutMs * LOOKUP_ROUNDS
            askMore()
            while (inFlight > 0 && node.now() < deadline) {
                done.poll(timeoutMs + POLL_SLACK_MS, TimeUnit.MILLISECONDS)?.let { (c, r) ->
                    inFlight--
                    take(c, r)
                }
                askMore()
            }
        }

        private fun take(c: Candidate, r: VuzeReply?) {
            when (val a = r?.answer) {
                is VuzeAnswer.FindNode -> {
                    c.state = State.ANSWERED
                    c.token = a.randomId
                    a.contacts.forEach(::add)
                }

                is VuzeAnswer.FindValue -> {
                    c.state = State.ANSWERED
                    a.contacts.forEach(::add)
                    a.values?.forEach { v -> values[v.originator.address.toString() + VuzeIds.hex(v.bytes)] = v }
                    if (a.values != null && a.diversification != VuzeWire.DIV_NONE) diversification = a.diversification
                }

                else -> {
                    c.state = State.FAILED
                    node.table.failed(c.contact)
                }
            }
        }

        fun result(): Result {
            val closest = byDistance(seen.values.filter { it.state == State.ANSWERED }).take(k).map { Found(it.contact, it.token) }
            return Result(closest, values.values.toList(), diversification, asked)
        }
    }

    companion object {
        const val ALPHA = 5
        const val MAX_VALUES = 255

        /** A lookup gives up after this many request timeouts in all (a dead network never hangs it). */
        const val LOOKUP_ROUNDS = 6
        const val POLL_SLACK_MS = 500L
    }
}
