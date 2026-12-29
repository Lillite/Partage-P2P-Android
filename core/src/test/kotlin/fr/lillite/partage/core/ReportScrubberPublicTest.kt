package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DG-4 et DG-6 (rapport du 10 déc.) : les mots de l'appli restent lisibles, les paquets bruts disparaissent. */
class ReportScrubberPublicTest {

    @Test fun appWordsAndClassNamesStayReadable() {
        val s = ReportScrubber(listOf("Mon Film Secret"), publicWords = listOf("natif", "StrictMode"))
        assertEquals("Partage P2P 1.0 · rapport « natif »", s.scrub("Partage P2P 1.0 · rapport « natif »"))
        assertEquals("Anomalie « StrictMode » : Android signale « LeakedClosableViolation »",
            s.scrub("Anomalie « StrictMode » : Android signale « LeakedClosableViolation »"))
        assertEquals("« IllegalStateException »", s.scrub("« IllegalStateException »"))
        // Still hidden: free text and private values between « ».
        assertFalse(s.scrub("message « Salut, à demain »").contains("Salut"))
        assertFalse(s.scrub("fichier « Mon Film Secret »").contains("Mon Film Secret"))
        assertFalse(s.scrub("« autre mot »").contains("autre mot"))
        // Names that only end like a Java type stay hidden.
        assertFalse(s.scrub("« Trial.and.Error »").contains("Trial"))
        assertFalse(s.scrub("« xX_KillerException »").contains("Killer"))
        assertEquals("« android.os.strictmode.LeakedClosableViolation »", s.scrub("« android.os.strictmode.LeakedClosableViolation »"))
    }

    @Test fun buildIdsAreKeptOtherHashesNot() {
        val s = ReportScrubber()
        val id = "0123456789abcdef0123456789abcdef01234567"
        assertTrue(s.scrub("libtorrent4j.so (BuildId: $id)").contains(id))
        assertFalse(s.scrub("torrent $id ajouté").contains(id))
    }

    /** DG-41 : sans ces numéros, une pile d'appels raccourcie ne se relit plus. */
    @Test fun stackIdsAreKept() {
        val s = ReportScrubber()
        val id = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        listOf(
            "\tat fr.lillite.partage.MainActivity.b(r8-map-id-$id:7)",
            "\tat k75.f(dex-id-${id.take(40)}-19645:87)",
            "libc.so (__pthread_start(void*) (.__uniq.67847048707805468364044055584648682506)+184)",
        ).forEach { assertEquals(it, s.scrub(it)) }
        assertFalse(s.scrub("map-id-$id").contains(id))
    }

    @Test fun packetDumpsAreMasked() {
        // Shape of StrictMode's cleartext report; documentation addresses only (192.0.2.x, 198.51.100.x).
        val dump = "Detected cleartext network traffic from UID 10000 to /198.51.100.70x00000000 45 00 00 8B 21 A9 40 00 40 11 6C A0 C0 00 02 05 E...!.@.@.l.....\n" +
            "0x00000010 C6 33 64 07 F4 DF 72 8B 00 77 AC A1 64 31 3A 61 .3d...r..w..d1:a\n" +
            "0x00000020 64 32 3A 69 64 32 30 3A B0 97 78 B0 7B 09 26 17 d2:id20:..x.{.&.\n" +
            "0x00000030 0A AA C9 AA 92 70 E7 BA AC 15 4E D6 39 3A 69 6E .....p....N.9:in\n" +
            "0x00000080 4C 54 02 13 31 3A 79 31 3A 71 65                LT..1:y1:qe \n" +
            "\tat android.os.StrictMode.onCleartextNetworkDetected(StrictMode.java:2723)"
        val out = ReportScrubber().scrub(dump)
        assertFalse(out, out.contains("0x000000"))
        assertFalse(out, out.contains("B0 97 78"))
        assertFalse(out, out.contains("198.51.100.7"))
        assertFalse(out, out.contains("info_hash") || out.contains("d1:a"))
        assertTrue(out, out.contains("[paquet masqué]"))
        assertTrue(out, out.contains("at android.os.StrictMode.onCleartextNetworkDetected"))
    }
}
