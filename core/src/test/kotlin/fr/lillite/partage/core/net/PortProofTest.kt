package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Texts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** CX-44 (verdict of « Tester mes ports maintenant ») and CX-56 (UDP proved by real incoming traffic). */
class PortProofTest {
    @After fun french() { Texts.locale = Locale.FRANCE }

    private val tcp = MapProtocol.TCP
    private val udp = MapProtocol.UDP

    private fun st(owner: String, p: MapProtocol, port: Int, public: Int? = port, ipv4: Boolean = true) =
        PortState(PortDecl(owner, p, port, "test", ipv4 = ipv4), public, "UPnP", confirmed = public != null)

    private val bt = listOf(st("BitTorrent", tcp, 6881), st("BitTorrent", udp, 6881))
    private val emule = listOf(st("eMule", tcp, 4662), st("eMule", udp, 4672), st("eMule", udp, 4665))

    private fun none(@Suppress("UNUSED_PARAMETER") d: PortDecl) = PortChecks.Signals()

    private fun answer(open: Boolean?, detail: String = if (open == true) "reachable" else "refused") = PortChecks.TcpAnswer(open, detail)

    @Test
    fun openBox() {
        val log = InboundLog().apply { saw("BitTorrent", udp, 6881, Proof.INCOMING_UTP) }
        val r = PortChecks.check(bt + emule, log, { d ->
            when {
                d.owner == "eMule" && d.protocol == tcp -> PortChecks.Signals(proofs = setOf(Proof.SERVER_HIGH_ID))
                d.owner == "eMule" && d.port == 4665 -> PortChecks.Signals(proofs = setOf(Proof.KAD_UDP_OPEN))
                else -> PortChecks.Signals()
            }
        }) { answer(true) }
        assertEquals(
            listOf(PortVerdict.OPEN, PortVerdict.OPEN, PortVerdict.OPEN, PortVerdict.UNKNOWN, PortVerdict.OPEN),
            r.map { it.verdict },
        )
        // the queue port of eMule carries no traffic that proves it: said plainly, never « open »
        assertEquals("eMule UDP 4672 : pas encore de preuve", r[3].line().text())
        assertEquals("BitTorrent UDP 6881 : ouvert (une connexion µTP entrante reçue)", r[1].line().text())
    }

    @Test
    fun closedBox() {
        val r = PortChecks.check(bt + emule, InboundLog(), { d ->
            if (d.owner == "eMule" && d.protocol == tcp) PortChecks.Signals(refusals = setOf(Refusal.SERVER_LOW_ID, Refusal.KAD_TCP_FIREWALLED)) else PortChecks.Signals()
        }) { answer(false) }
        // no UDP refusal exists (silence proves nothing): closed TCP, unknown UDP
        assertEquals(
            listOf(PortVerdict.CLOSED, PortVerdict.UNKNOWN, PortVerdict.CLOSED, PortVerdict.UNKNOWN, PortVerdict.UNKNOWN),
            r.map { it.verdict },
        )
        assertEquals(
            "eMule TCP 4662 : fermé (le serveur eD2k a donné une ID basse, aucun nœud Kad n'a pu se connecter, le service de test n'a pas pu se connecter)",
            r[2].line().text(),
        )
    }

    @Test
    fun partlyOpenBox() {
        // TCP forwarded, UDP not: the test service connects, no µTP peer nor Kad node ever comes in
        val r = PortChecks.check(bt + emule, InboundLog(), ::none) { answer(true) }
        assertEquals(listOf(PortVerdict.OPEN, PortVerdict.UNKNOWN, PortVerdict.OPEN, PortVerdict.UNKNOWN, PortVerdict.UNKNOWN), r.map { it.verdict })
    }

    @Test
    fun realIncomingTrafficWinsOverAFailedTest() {
        val log = InboundLog().apply { saw("BitTorrent", tcp, 6881, Proof.INCOMING_TCP) }
        assertEquals(PortVerdict.OPEN, PortChecks.check(bt, log, ::none) { answer(null, "délai dépassé") }[0].verdict)
        assertEquals(PortVerdict.OPEN, PortChecks.check(bt, log, ::none) { answer(false) }[0].verdict)
    }

    @Test
    fun aTestWithoutAnswerSaysSo() {
        val r = PortChecks.check(bt, InboundLog(), ::none) { answer(null, "délai dépassé") }
        assertEquals("BitTorrent TCP 6881 : pas encore de preuve (le service de test n'a pas répondu : délai dépassé)", r[0].line().text())
    }

    @Test
    fun ipv6NeverSpeaksForTheBox() {
        // a peer that came in over IPv6 (through the IPv6 firewall's hole) says nothing of the IPv4 forwarding
        val log = InboundLog().apply { saw("BitTorrent", tcp, 6881, Proof.INCOMING_TCP, ipv6 = true) }
        val r = PortChecks.check(bt, log, ::none) { answer(false) }
        assertEquals(PortVerdict.CLOSED, r[0].verdict)
        assertEquals(setOf(Proof.INCOMING_TCP), r[0].ipv6Proofs)
        assertEquals(
            "BitTorrent TCP 6881 : fermé (le service de test n'a pas pu se connecter) ; IPv6 : ouvert (une connexion entrante reçue)",
            r[0].line().text(),
        )
        // the test service that reached the phone over IPv6 tested the phone, not the box
        val v6 = PortChecks.check(bt, InboundLog(), ::none) { PortChecks.TcpAnswer(true, "reachable", ipv6 = true) }
        assertEquals(PortVerdict.UNKNOWN, v6[0].verdict)
        assertEquals(setOf(Proof.TEST_SERVICE), v6[0].ipv6Proofs)
        // on another public port, nothing listens on the phone's IPv6 side: no proof either way
        val moved = PortChecks.check(listOf(st("BitTorrent", tcp, 6881, public = 40000)), InboundLog(), ::none) { PortChecks.TcpAnswer(true, "reachable", ipv6 = true) }
        assertTrue(moved[0].ipv6Proofs.isEmpty())
    }

    @Test
    fun aNewNetworkForgetsTheTrafficSeen() {
        val log = InboundLog().apply { saw("BitTorrent", udp, 6881, Proof.INCOMING_UTP) }
        log.networkChanged()
        assertEquals(PortVerdict.UNKNOWN, PortChecks.check(bt, log, ::none) { null }[1].verdict)
    }

    @Test
    fun theTestServiceIsAskedOnThePublicPortOnceAndNeverForUdp() {
        val asked = ArrayList<Int>()
        val states = listOf(
            st("BitTorrent", tcp, 6881, public = 40000), st("BitTorrent", udp, 6881),
            // a clash on one public port (CX-57): never asked, the answer could belong to either
            st("I2P", tcp, 7000, public = 40000),
            // without an automatic opening: a forwarding made by hand is tested on the port itself
            st("eMule", tcp, 4662, public = null, ipv4 = false),
        )
        val r = PortChecks.check(states, InboundLog(), ::none) { asked += it; answer(true) }
        assertEquals(listOf(4662), asked)
        assertEquals(PortVerdict.UNKNOWN, r[0].verdict)
        assertEquals("BitTorrent TCP 6881 (box : 40000) : pas encore de preuve (même port public que I2P : la box ne l'envoie qu'à un seul, test impossible à attribuer)", r[0].line().text())
        assertNull(r[1].testDetail)
        assertEquals(PortVerdict.UNKNOWN, r[2].verdict)
        assertEquals("I2P TCP 7000 (box : 40000) : pas encore de preuve (même port public que BitTorrent : la box ne l'envoie qu'à un seul, test impossible à attribuer)", r[2].line().text())
        assertEquals(PortVerdict.OPEN, r[3].verdict)
    }

    @Test
    fun saidInEnglishToo() {
        Texts.locale = Locale.ENGLISH
        val r = PortChecks.check(listOf(st("eMule", udp, 4665)), InboundLog(), { PortChecks.Signals(proofs = setOf(Proof.KAD_UDP_OPEN)) }) { null }
        assertEquals("eMule UDP 4665: open (Kad nodes we never contacted write to us)", r[0].line().text())
        val keys = PortVerdict.values().map { "ports.verdict.${it.name.lowercase()}" } +
            Proof.values().map { "ports.proof.${it.name.lowercase()}" } + Refusal.values().map { "ports.refusal.${it.name.lowercase()}" }
        keys.forEach { k -> assertTrue(k, Texts.table("en").containsKey(k) && Texts.table("fr").containsKey(k)) }
    }
}
