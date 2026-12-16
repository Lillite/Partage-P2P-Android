package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Msg

/**
 * CX-56: what shows that a port is reached from the Internet. [strong] proofs are real traffic that
 * came in from outside; a weak one only makes it probable (a DHT node that already heard from us
 * may get through the box's short-lived opening for our own packets).
 */
enum class Proof(val strong: Boolean) {
    /** The outside test service opened a TCP connection to the port (TCP only). */
    TEST_SERVICE(true),

    /** The eD2k server connected back to us and gave a high ID (its own TCP test). */
    SERVER_HIGH_ID(true),

    /** A peer opened a TCP connection to us. */
    INCOMING_TCP(true),

    /** A peer opened a µTP connection to us (UDP), not a hole we punched ourselves. */
    INCOMING_UTP(true),

    /** Kad's own check: other nodes reached our UDP port. */
    KAD_OPEN(true),

    /** I2P's peer test: other routers reached us (i2pd says « OK »). */
    I2P_OK(true),

    /** DHT nodes send us queries: probable only. */
    DHT_QUERIES(false),
    ;

    fun text(): Msg = Msg("ports.proof.${name.lowercase()}")
}

/** CX-56: what shows that a port is closed from the Internet. */
enum class Refusal {
    /** The outside test service could not open a TCP connection. */
    TEST_SERVICE,

    /** The eD2k server could not connect back: low ID. */
    SERVER_LOW_ID,

    /** Kad's own check found a firewall on our UDP port. */
    KAD_FIREWALLED,

    /** I2P's peer test: other routers cannot reach us (i2pd says « firewalled »). */
    I2P_FIREWALLED,
    ;

    fun text(): Msg = Msg("ports.refusal.${name.lowercase()}")
}

/** CX-44: what a port check says, in one word. */
enum class PortVerdict {
    /** Real traffic from the Internet came in. */
    OPEN,

    /** Only weak signs that it is open. */
    PROBABLY_OPEN,

    /** A check says it is closed and no traffic came in. */
    CLOSED,

    /** Nothing says either way yet (a test service that did not answer, UDP with no traffic yet). */
    UNKNOWN,
    ;

    fun text(): Msg = Msg("ports.verdict.${name.lowercase()}")

    companion object {
        /**
         * Real incoming traffic wins over a refusal: a port that let a peer in is open, whatever a
         * check that may have failed says (a test service that timed out, a Kad check still running).
         */
        fun of(proofs: Set<Proof>, refusals: Set<Refusal>): PortVerdict = when {
            proofs.any { it.strong } -> OPEN
            refusals.isNotEmpty() -> CLOSED
            proofs.isNotEmpty() -> PROBABLY_OPEN
            else -> UNKNOWN
        }
    }
}

/** CX-44: one declared port after « Tester mes ports maintenant ». */
data class PortCheck(
    val state: PortState,
    val proofs: Set<Proof>,
    val refusals: Set<Refusal>,
    /** What the test service answered for this port, null when it was not asked (UDP) or did not answer. */
    val testDetail: String? = null,
) {
    val verdict: PortVerdict get() = PortVerdict.of(proofs, refusals)

    /** « BitTorrent TCP 6881 (box : 40000) : ouvert (une connexion entrante reçue) ». */
    fun line(): Msg {
        val d = state.decl
        // what decided: the refusals of a closed port, otherwise the strongest proofs
        val decided = if (verdict == PortVerdict.CLOSED) refusals.map { it.text() } else proofs.filter { it.strong }.ifEmpty { proofs }.map { it.text() }
        val word = verdict.text().text()
        val said = if (decided.isEmpty()) word else Msg("ports.check.because", word, decided.joinToString(", ") { it.text() }).text()
        val outside = state.publicPort?.takeIf { it != d.port }
        return if (outside == null) {
            Msg("ports.check.line", d.owner, d.protocol.name, d.port, said)
        } else {
            Msg("ports.check.lineMoved", d.owner, d.protocol.name, d.port, outside, said)
        }
    }
}

/**
 * CX-56: the traffic that came in from the Internet on this network, per network, protocol and
 * port. Each network reports what it saw ([saw]); a new network (Wi-Fi to mobile data, another
 * box) forgets everything ([networkChanged]): a port open on the old box says nothing of the new one.
 */
class InboundLog {
    private val seen = java.util.concurrent.ConcurrentHashMap<Triple<String, MapProtocol, Int>, MutableSet<Proof>>()

    fun saw(owner: String, protocol: MapProtocol, port: Int, proof: Proof) {
        seen.computeIfAbsent(Triple(owner, protocol, port)) { java.util.concurrent.ConcurrentHashMap.newKeySet() }.add(proof)
    }

    fun proofs(owner: String, protocol: MapProtocol, port: Int): Set<Proof> = seen[Triple(owner, protocol, port)]?.toSet().orEmpty()

    fun networkChanged() = seen.clear()
}

/**
 * CX-44: puts together, for each declared port, the traffic seen ([InboundLog]), what the network
 * itself says ([signals]) and, for TCP, the outside test service ([tcpTest], asked on the public port).
 */
object PortChecks {
    /** What a network knows of one of its ports right now (Kad's check, the server's ID, I2P's peer test). */
    data class Signals(val proofs: Set<Proof> = emptySet(), val refusals: Set<Refusal> = emptySet())

    fun check(
        states: List<PortState>,
        inbound: InboundLog,
        signals: (PortDecl) -> Signals,
        /** Public TCP port to (open, detail); open is null when the service did not answer. */
        tcpTest: (Int) -> Pair<Boolean?, String>?,
    ): List<PortCheck> {
        // one question per public port: two networks never share one (CX-57), a clash is asked once
        val asked = HashMap<Int, Pair<Boolean?, String>?>()
        return states.map { st ->
            val d = st.decl
            val s = signals(d)
            val proofs = inbound.proofs(d.owner, d.protocol, d.port) + s.proofs
            val refusals = s.refusals.toMutableSet()
            var detail: String? = null
            if (d.protocol == MapProtocol.TCP && d.ipv4) {
                val public = st.publicPort ?: d.port
                val r = asked.getOrPut(public) { tcpTest(public) }
                detail = r?.second
                when (r?.first) {
                    true -> return@map PortCheck(st, proofs + Proof.TEST_SERVICE, refusals, detail)
                    false -> refusals += Refusal.TEST_SERVICE
                    null -> Unit
                }
            }
            PortCheck(st, proofs, refusals, detail)
        }
    }
}
