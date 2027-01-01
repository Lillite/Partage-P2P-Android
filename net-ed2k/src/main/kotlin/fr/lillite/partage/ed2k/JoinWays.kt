package fr.lillite.partage.ed2k

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** How a client that nobody can connect to was joined all the same (TM-1, TM-2, TM-10, AE-1). */
enum class JoinWay {
    /** The server we share with it introduced us (ed2k-server's hole punch, Lugdunum's callback). */
    SERVER,

    /** Its own server, where we are not logged in, introduced us. */
    OTHER_SERVER,

    /** A Kad relay (« buddy ») passed our rendezvous on. */
    KAD_RELAY,

    /** Asked straight over UDP: its UDP port is open though its TCP port is closed. */
    DIRECT_UDP,
}

/** What each way gave: asked (attempts), joined (streams really opened), and those that came to us. */
data class JoinCount(val asked: Int = 0, val joined: Int = 0, val received: Int = 0)

/** Counters of [JoinWay] since the engine was made, read by the diagnostic. */
class JoinCounters {
    private class Cell(val asked: AtomicInteger = AtomicInteger(), val joined: AtomicInteger = AtomicInteger(), val received: AtomicInteger = AtomicInteger())

    private val cells = ConcurrentHashMap<JoinWay, Cell>()

    private fun cell(w: JoinWay) = cells.getOrPut(w) { Cell() }

    fun asked(w: JoinWay) { cell(w).asked.incrementAndGet() }

    fun joined(w: JoinWay) { cell(w).joined.incrementAndGet() }

    fun received(w: JoinWay) { cell(w).received.incrementAndGet() }

    fun snapshot(): Map<JoinWay, JoinCount> = JoinWay.entries.associateWith { w ->
        cells[w]?.let { JoinCount(it.asked.get(), it.joined.get(), it.received.get()) } ?: JoinCount()
    }
}
