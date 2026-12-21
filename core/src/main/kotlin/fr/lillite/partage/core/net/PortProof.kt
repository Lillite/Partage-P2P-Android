package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Msg

/**
 * CX-56: what shows that a port is reached from the Internet. Only real traffic that came in from
 * outside by itself counts: an answer to our own packets gets through the box's short-lived opening
 * for them and proves nothing (DHT answers, and DHT queries from nodes we wrote to, are left out).
 */
enum class Proof {
    /** The outside test service opened a TCP connection to the port (TCP only). */
    TEST_SERVICE,

    /** The eD2k server connected back to us and gave a high ID (its own TCP test). */
    SERVER_HIGH_ID,

    /** Kad's TCP check: other nodes connected to our TCP port. */
    KAD_TCP_OPEN,

    /** A peer from the Internet opened a TCP connection to us by itself. */
    INCOMING_TCP,

    /** A peer from the Internet opened a µTP connection to us by itself (UDP), not a hole we punched. */
    INCOMING_UTP,

    /** Kad's UDP check: requests from at least two nodes we never wrote to. */
    KAD_UDP_OPEN,

    /** I2P's peer test: other routers reached us (i2pd says « OK »). */
    I2P_OK,
    ;

    fun text(): Msg = Msg("ports.proof.${name.lowercase()}")
}

/** CX-56: what shows that a port is closed from the Internet. */
enum class Refusal {
    /** The outside test service could not open a TCP connection. */
    TEST_SERVICE,

    /** The eD2k server could not connect back: low ID. */
    SERVER_LOW_ID,

    /** Kad's TCP check: no node could connect to our TCP port. */
    KAD_TCP_FIREWALLED,

    /** I2P's peer test: other routers cannot reach us (i2pd says « firewalled »). */
    I2P_FIREWALLED,
    ;

    fun text(): Msg = Msg("ports.refusal.${name.lowercase()}")
}

/** CX-44: what a port check says, in one word. */
enum class PortVerdict {
    /** Real traffic from the Internet came in. */
    OPEN,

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
            proofs.isNotEmpty() -> OPEN
            refusals.isNotEmpty() -> CLOSED
            else -> UNKNOWN
        }
    }
}

/**
 * CX-44: one declared port after « Tester mes ports maintenant ». [proofs] and [refusals] speak of
 * the box (IPv4, its forwarding); [ipv6Proofs] of the box's IPv6 firewall, apart: a peer that came
 * in over IPv6 says nothing of the IPv4 forwarding, and the reverse.
 */
data class PortCheck(
    val state: PortState,
    val proofs: Set<Proof>,
    val refusals: Set<Refusal>,
    /** What the test service answered when it settled nothing (no answer, IPv6, shared port), null otherwise. */
    val testDetail: Msg? = null,
    val ipv6Proofs: Set<Proof> = emptySet(),
) {
    val verdict: PortVerdict get() = PortVerdict.of(proofs, refusals)

    /** « BitTorrent TCP 6881 (box : 40000) : ouvert (une connexion entrante reçue) ». */
    fun line(): Msg {
        val d = state.decl
        // what decided: the proofs of an open port, the refusals of a closed one, the test's answer otherwise
        val decided = when (verdict) {
            PortVerdict.OPEN -> proofs.map { it.text() }
            PortVerdict.CLOSED -> refusals.map { it.text() }
            PortVerdict.UNKNOWN -> listOfNotNull(testDetail)
        }
        val word = verdict.text().text()
        val said = if (decided.isEmpty()) word else Msg("ports.check.because", word, decided.joinToString(", ") { it.text() }).text()
        val withV6 = if (ipv6Proofs.isEmpty()) said else Msg("ports.check.ipv6Open", said, ipv6Proofs.joinToString(", ") { it.text().text() }).text()
        val outside = state.publicPort?.takeIf { it != d.port }
        return if (outside == null) {
            Msg("ports.check.line", d.owner, d.protocol.name, d.port, withV6)
        } else {
            Msg("ports.check.lineMoved", d.owner, d.protocol.name, d.port, outside, withV6)
        }
    }
}

/**
 * CX-56: the traffic that came in from the Internet on this network, per network, protocol, port and
 * address family. Each network reports what it saw ([saw]); a new network (Wi-Fi to mobile data,
 * another box) forgets everything ([networkChanged]): a port open on the old box says nothing of the new one.
 */
class InboundLog {
    private data class Key(val owner: String, val protocol: MapProtocol, val port: Int, val ipv6: Boolean)

    private val seen = java.util.concurrent.ConcurrentHashMap<Key, MutableSet<Proof>>()

    fun saw(owner: String, protocol: MapProtocol, port: Int, proof: Proof, ipv6: Boolean = false) {
        seen.computeIfAbsent(Key(owner, protocol, port, ipv6)) { java.util.concurrent.ConcurrentHashMap.newKeySet() }.add(proof)
    }

    fun proofs(owner: String, protocol: MapProtocol, port: Int, ipv6: Boolean = false): Set<Proof> =
        seen[Key(owner, protocol, port, ipv6)]?.toSet().orEmpty()

    fun networkChanged() = seen.clear()
}

/**
 * CX-44: puts together, for each declared port, the traffic seen ([InboundLog]), what the network
 * itself says ([signals]) and, for TCP, the outside test service ([tcpTest], asked on the public port).
 */
object PortChecks {
    /** What a network knows of one of its ports right now (Kad's checks, the server's ID, I2P's peer test). */
    data class Signals(
        val proofs: Set<Proof> = emptySet(),
        val refusals: Set<Refusal> = emptySet(),
        val ipv6Proofs: Set<Proof> = emptySet(),
    )

    /** The test service's answer: [open] null when it did not answer; [ipv6] when it reached the phone over IPv6. */
    data class TcpAnswer(val open: Boolean?, val detail: String, val ipv6: Boolean = false)

    fun check(
        states: List<PortState>,
        inbound: InboundLog,
        signals: (PortDecl) -> Signals,
        /** Asks the test service about a public TCP port; null when it could not be asked. */
        tcpTest: (Int) -> TcpAnswer?,
    ): List<PortCheck> {
        // a public TCP port two networks claim (CX-57): the box forwards it to one of them at most and
        // nothing says which, so the service is not asked and neither gets its answer
        val owners = states.filter { it.decl.protocol == MapProtocol.TCP }
            .groupBy({ it.publicPort ?: it.decl.port }, { it.decl.owner })
            .mapValues { (_, o) -> o.distinct() }
        val asked = HashMap<Int, TcpAnswer?>()
        return states.map { st ->
            val d = st.decl
            val s = signals(d)
            val proofs = (inbound.proofs(d.owner, d.protocol, d.port) + s.proofs).toMutableSet()
            val refusals = s.refusals.toMutableSet()
            val v6 = (inbound.proofs(d.owner, d.protocol, d.port, ipv6 = true) + s.ipv6Proofs).toMutableSet()
            var detail: Msg? = null
            // asked even without an automatic opening: a forwarding made by hand in the box is tested too
            if (d.protocol == MapProtocol.TCP) {
                val public = st.publicPort ?: d.port
                val others = owners[public].orEmpty() - d.owner
                val r = if (others.isEmpty()) asked.getOrPut(public) { tcpTest(public) } else null
                when {
                    others.isNotEmpty() -> detail = Msg("ports.test.sharedPort", others.joinToString())

                    r == null -> Unit

                    // over IPv6 the service reached the phone itself, not the box's forwarding
                    r.ipv6 -> {
                        detail = Msg("ports.test.overIpv6", r.detail)
                        if (r.open == true && public == d.port) v6 += Proof.TEST_SERVICE
                    }

                    r.open == true -> proofs += Proof.TEST_SERVICE

                    r.open == false -> refusals += Refusal.TEST_SERVICE

                    else -> detail = Msg("ports.test.noAnswer", r.detail)
                }
            }
            PortCheck(st, proofs, refusals, detail, v6)
        }
    }
}
