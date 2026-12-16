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
    private val emule = listOf(st("eMule", tcp, 4662), st("eMule", udp, 4672), st("eMule", udp, 4673))

    private fun none(@Suppress("UNUSED_PARAMETER") d: PortDecl) = PortChecks.Signals()

    @Test
    fun openBox() {
        val log = InboundLog().apply { saw("BitTorrent", udp, 6881, Proof.INCOMING_UTP) }
        val r = PortChecks.check(bt + emule, log, { d ->
            when {
                d.owner == "eMule" && d.protocol == tcp -> PortChecks.Signals(proofs = setOf(Proof.SERVER_HIGH_ID))
                d.owner == "eMule" && d.port == 4673 -> PortChecks.Signals(proofs = setOf(Proof.KAD_OPEN))
                else -> PortChecks.Signals()
            }
        }) { true to "reachable" }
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
            when {
                d.owner == "eMule" && d.protocol == tcp -> PortChecks.Signals(refusals = setOf(Refusal.SERVER_LOW_ID))
                d.owner == "eMule" && d.port == 4673 -> PortChecks.Signals(refusals = setOf(Refusal.KAD_FIREWALLED))
                else -> PortChecks.Signals()
            }
        }) { false to "refused" }
        assertEquals(
            listOf(PortVerdict.CLOSED, PortVerdict.UNKNOWN, PortVerdict.CLOSED, PortVerdict.UNKNOWN, PortVerdict.CLOSED),
            r.map { it.verdict },
        )
        assertEquals("eMule TCP 4662 : fermé (le serveur eD2k a donné une ID basse, le service de test n'a pas pu se connecter)", r[2].line().text())
        assertEquals("refused", r[0].testDetail)
    }

    @Test
    fun partlyOpenBox() {
        // TCP forwarded, UDP not: the test service connects, Kad sees a firewall
        val r = PortChecks.check(emule, InboundLog(), { d ->
            if (d.port == 4673) PortChecks.Signals(refusals = setOf(Refusal.KAD_FIREWALLED)) else PortChecks.Signals()
        }) { true to "reachable" }
        assertEquals(listOf(PortVerdict.OPEN, PortVerdict.UNKNOWN, PortVerdict.CLOSED), r.map { it.verdict })
    }

    @Test
    fun realIncomingTrafficWinsOverAFailedTest() {
        val log = InboundLog().apply { saw("BitTorrent", tcp, 6881, Proof.INCOMING_TCP) }
        val r = PortChecks.check(bt, log, ::none) { null to "test impossible : délai dépassé" }
        assertEquals(PortVerdict.OPEN, r[0].verdict)
        val closed = PortChecks.check(bt, log, ::none) { false to "refused" }
        assertEquals(PortVerdict.OPEN, closed[0].verdict)
    }

    @Test
    fun dhtQueriesAloneOnlyMakeItProbable() {
        val log = InboundLog().apply { saw("BitTorrent", udp, 6881, Proof.DHT_QUERIES) }
        val r = PortChecks.check(bt, log, ::none) { null to "" }
        assertEquals(PortVerdict.PROBABLY_OPEN, r[1].verdict)
        assertEquals(PortVerdict.UNKNOWN, r[0].verdict)
    }

    @Test
    fun aNewNetworkForgetsTheTrafficSeen() {
        val log = InboundLog().apply { saw("BitTorrent", udp, 6881, Proof.INCOMING_UTP) }
        log.networkChanged()
        assertEquals(PortVerdict.UNKNOWN, PortChecks.check(bt, log, ::none) { null to "" }[1].verdict)
    }

    @Test
    fun theTestServiceIsAskedOnThePublicPortOnceAndNeverForUdp() {
        val asked = ArrayList<Int>()
        val states = listOf(
            st("BitTorrent", tcp, 6881, public = 40000), st("BitTorrent", udp, 6881),
            // a clash on one public port (CX-57) is asked once
            st("I2P", tcp, 7000, public = 40000),
            // not opened for IPv4: nothing to ask the box's side about
            st("eMule", tcp, 4662, public = null, ipv4 = false),
        )
        val r = PortChecks.check(states, InboundLog(), ::none) { asked += it; true to "reachable" }
        assertEquals(listOf(40000), asked)
        assertEquals("BitTorrent TCP 6881 (box : 40000) : ouvert (le service de test a pu se connecter)", r[0].line().text())
        assertNull(r[1].testDetail)
        assertEquals(PortVerdict.UNKNOWN, r[3].verdict)
    }

    @Test
    fun saidInEnglishToo() {
        Texts.locale = Locale.ENGLISH
        val r = PortChecks.check(listOf(st("eMule", udp, 4673)), InboundLog(), { PortChecks.Signals(proofs = setOf(Proof.KAD_OPEN)) }) { null }
        assertEquals("eMule UDP 4673: open (other Kad nodes reach us)", r[0].line().text())
        assertTrue(PortVerdict.values().all { Texts.table("en").containsKey("ports.verdict.${it.name.lowercase()}") })
    }
}
