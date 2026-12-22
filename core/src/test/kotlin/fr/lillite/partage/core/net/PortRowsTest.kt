package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Texts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** CX-55 (state of each port on screen, one test per state) and CX-38 (manual guide only when everything failed). */
class PortRowsTest {
    @After fun french() { Texts.locale = Locale.FRANCE }

    private val tcp = MapProtocol.TCP
    private val udp = MapProtocol.UDP
    private val now = 1_000_000_000L

    private fun decl(owner: String, p: MapProtocol, port: Int, ipv4: Boolean = true, ipv6: Boolean = true) =
        PortDecl(owner, p, port, "pairs", ipv4 = ipv4, ipv6 = ipv6)

    private fun texts(r: PortRow) = r.lines.map { it.text() }

    @Test
    fun openedByTheNetworkItself() {
        val r = PortRows.of(listOf(PortState(decl("BitTorrent", tcp, 6881), 6881, "BitTorrent")), ipv6Open = setOf(tcp to 6881), now = now).single()
        assertEquals(PortRowKind.OPEN, r.kind)
        assertEquals("BitTorrent TCP 6881 (pairs)", r.title.text())
        assertEquals(listOf("ouvert par BitTorrent lui-même, port public 6881", "IPv6 : trou ouvert dans le pare-feu de la box"), texts(r))
    }

    @Test
    fun openedByTheRegistryWithLeaseAndCheck() {
        val st = PortState(decl("I2P", udp, 22000, ipv6 = false), 41000, "UPnP", confirmed = true, leaseEndsAtMillis = now + 3_600_000, checkedAtMillis = now - 120_000)
        val r = PortRows.of(listOf(st), now = now).single()
        assertEquals(PortRowKind.OPEN, r.kind)
        assertEquals(
            listOf(
                "ouvert par UPnP, port public 41000, règle vue sur la box",
                "bail : encore 1 h 0 min, renouvelé à mi-parcours",
                "dernière vérification de la box : il y a 2 min 0 s",
            ),
            texts(r),
        )
    }

    @Test
    fun unconfirmedAndLeaseOver() {
        val st = PortState(decl("I2P", tcp, 22000, ipv6 = false), 22000, "NAT-PMP", confirmed = false, leaseEndsAtMillis = now - 1)
        assertEquals(listOf("ouvert par NAT-PMP, port public 22000, sans confirmation par la box", "bail échu, renouvellement en cours"), texts(PortRows.of(listOf(st), now = now).single()))
    }

    @Test
    fun notOpenWithItsCause() {
        val st = PortState(decl("eMule", tcp, 4662), null, null, note = "refusé par la box")
        val r = PortRows.of(listOf(st), ipv6Firewall = false, now = now).single()
        assertEquals(PortRowKind.NOT_OPEN, r.kind)
        assertEquals(listOf("pas encore ouvert sur la box", "IPv6 : ouverture du pare-feu coupée dans les réglages", "cause : refusé par la box"), texts(r))
    }

    @Test
    fun ipv6OnlyWhenOpeningIsOff() {
        val r = PortRows.of(listOf(PortState(decl("BitTorrent", tcp, 6881, ipv4 = false), null, null)), now = now).single()
        assertEquals(listOf("ouverture sur la box coupée dans les réglages (IPv6 seulement)", "IPv6 : pas de trou ouvert dans le pare-feu de la box"), texts(r))
    }

    @Test
    fun conflictBetweenTwoNetworks() {
        val rows = PortRows.of(listOf(PortState(decl("BitTorrent", tcp, 6881), null, null), PortState(decl("I2P", tcp, 6881), null, null)), now = now)
        assertEquals(listOf(PortRowKind.CONFLICT, PortRowKind.CONFLICT), rows.map { it.kind })
    }

    @Test
    fun localOnlyNeverOpened() {
        val st = PortState(decl("BitTorrent", udp, 6771), null, null)
        val r = PortRows.of(listOf(st), localOnly = { "la découverte locale BitTorrent (Wi-Fi seulement)" }, now = now).single()
        assertEquals(PortRowKind.LOCAL_ONLY, r.kind)
        assertEquals(listOf("jamais ouvert sur la box : même port que la découverte locale BitTorrent (Wi-Fi seulement)"), texts(r))
    }

    @Test
    fun lastTestDecidesTheColour() {
        val st = PortState(decl("eMule", tcp, 4662, ipv6 = false), 4662, "eMule")
        val closed = PortCheck(st, emptySet(), setOf(Refusal.TEST_SERVICE))
        val r = PortRows.of(listOf(st), checks = listOf(closed), now = now).single()
        assertEquals(PortRowKind.CLOSED, r.kind)
        assertEquals("dernier test : eMule TCP 4662 : fermé (le service de test n'a pas pu se connecter)", texts(r).last())
        val open = PortCheck(PortState(decl("eMule", udp, 4665, ipv6 = false), null, null), setOf(Proof.KAD_UDP_OPEN), emptySet())
        assertEquals(PortRowKind.OPEN, PortRows.of(listOf(open.state), checks = listOf(open), now = now).single().kind)
    }

    @Test
    fun guideOnlyWhenEveryOpeningFailed() {
        val emule = PortState(decl("eMule", tcp, 4662), null, null)
        val lsd = PortState(decl("BitTorrent", udp, 6771), null, null)
        val local: (PortState) -> String? = { if (it.decl.port == 6771) "LSD" else null }
        // nothing opened yet, nothing tried yet (start, new network): no guide
        assertFalse(PortRows.guideNeeded(PortRows.of(listOf(emule, lsd), localOnly = local, now = now), onBox = true))
        // the box refused, or the test proved it closed: the guide
        val refused = PortRows.of(listOf(emule.copy(note = "UPnP : 718"), lsd), localOnly = local, now = now)
        assertTrue(PortRows.guideNeeded(refused, onBox = true))
        val tested = PortRows.of(listOf(emule, lsd), checks = listOf(PortCheck(emule, emptySet(), setOf(Refusal.TEST_SERVICE))), localOnly = local, now = now)
        assertTrue(PortRows.guideNeeded(tested, onBox = true))
        // never on mobile data (no box to set), never when one port opened
        assertFalse(PortRows.guideNeeded(tested, onBox = false))
        val one = PortRows.of(listOf(PortState(decl("eMule", tcp, 4662), 4662, "eMule"), PortState(decl("eMule", udp, 4665), null, null, note = "refus")), now = now)
        assertFalse(PortRows.guideNeeded(one, onBox = true))
        assertFalse(PortRows.guideNeeded(emptyList(), onBox = true))
        // the box said yes without the rule (CX-37 BOX_FILTERS): the test proves it closed, the guide comes
        val saidYes = PortState(decl("eMule", tcp, 4662), 4662, "UPnP")
        val yesButClosed = PortRows.of(listOf(saidYes), checks = listOf(PortCheck(saidYes, emptySet(), setOf(Refusal.TEST_SERVICE))), now = now)
        assertTrue(PortRows.guideNeeded(yesButClosed, onBox = true))
        // the rules: the exact port and the phone's address, local-only ports left out
        assertEquals(listOf("TCP 4662 → 192.168.1.20:4662 (eMule, pairs)"), PortRows.forwardRules(refused, "192.168.1.20").map { it.text() })
        // two networks on one port: one rule only (the box refuses the second)
        val twice = PortRows.of(listOf(emule, PortState(decl("BitTorrent", tcp, 4662), null, null)), now = now)
        assertEquals(1, PortRows.forwardRules(twice, "192.168.1.20").size)
    }

    @Test
    fun saidInEnglishToo() {
        Texts.locale = Locale.ENGLISH
        val r = PortRows.of(listOf(PortState(decl("eMule", tcp, 4662), null, null)), now = now).single()
        assertEquals(listOf("not opened on the box yet", "IPv6: no hole open in the box's firewall"), texts(r))
    }
}
