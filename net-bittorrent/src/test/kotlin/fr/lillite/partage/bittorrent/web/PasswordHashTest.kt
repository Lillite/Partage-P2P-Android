package fr.lillite.partage.bittorrent.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** Web interface passwords kept only as qBittorrent's PBKDF2 hash; Basic checks remembered in memory only. */
class PasswordHashTest {
    /** Reference value computed outside the app (Python hashlib.pbkdf2_hmac sha512, 100 000 rounds, 64 bytes, salt 00..0f). */
    private val reference = "AAECAwQFBgcICQoLDA0ODw==:UC4grCR8uxnR4Gzyoule02IP9X8mRb7SaEfCylvs19kyzc76Vdb/0xQlSKu43sz2Dl4vz2SIZymUO3PvTxIfVQ=="

    @Test fun sameSchemeAsQbittorrent() {
        val h = PasswordHash.parse(reference)!!
        assertTrue(h.matches("adminadmin"))
        assertFalse(h.matches("adminadmin "))
        // the « @ByteArray(…) » of qBittorrent.conf is read as it is
        assertEquals(h, PasswordHash.parse("@ByteArray($reference)"))
        assertEquals(reference, h.encoded)
    }

    @Test fun freshSaltEachTimeAndNeverInClear() {
        val a = PasswordHash.of("motdepasse")
        val b = PasswordHash.of("motdepasse")
        assertNotEquals("même sel deux fois", a.encoded, b.encoded)
        assertTrue(a.matches("motdepasse") && b.matches("motdepasse"))
        assertFalse(a.encoded.contains("motdepasse"))
        assertEquals("PasswordHash(***)", a.toString())
        assertNull(PasswordHash.parse("motdepasse"))
        assertNull(PasswordHash.parse("AAAA:BBBB"))
    }

    @Test fun signInWithHashesOnly() {
        val auth = WebAuth(WebAccess(passwordHash = PasswordHash.of("motdepasse"), guestHash = PasswordHash.of("invite123")))
        val ip = InetAddress.getLoopbackAddress()
        assertTrue((auth.login(ip, "motdepasse", null) as WebAuth.Login.Ok).caller.full)
        assertFalse((auth.login(ip, "invite123", null) as WebAuth.Login.Ok).caller.full)
        assertEquals(WebAuth.Login.Wrong, auth.login(ip, "autrechose", null))
        // a new password ends the old one at once, even for an already checked Basic caller
        auth.access = auth.access.copy(passwordHash = PasswordHash.of("nouveaumdp"))
        assertEquals(WebAuth.Login.Wrong, auth.login(ip, "motdepasse", null))
        assertTrue(auth.login(ip, "nouveaumdp", null) is WebAuth.Login.Ok)
    }

    @Test fun anEmptyPasswordIsWrongNeverAnError() {
        val h = PasswordHash.of("motdepasse")
        assertFalse(h.matches(""))
        val auth = WebAuth(WebAccess(passwordHash = h))
        val ip = InetAddress.getLoopbackAddress()
        // wrong, and counted towards the lockout like any other
        repeat(5) { assertEquals(WebAuth.Login.Wrong, auth.login(ip, "", null)) }
        assertTrue(auth.login(ip, "motdepasse", null) is WebAuth.Login.Locked)
    }

    @Test fun noPasswordAtAllIsRefused() {
        assertTrue(runCatching { WebAccess() }.isFailure)
    }
}
