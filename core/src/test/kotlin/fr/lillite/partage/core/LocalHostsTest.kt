package fr.lillite.partage.core

import java.net.URI
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHostsTest {
    @Test
    fun onlyTheLocalNetworkMayUsePlainHttp() {
        listOf("localhost", "127.0.0.1", "192.168.1.20", "10.0.0.5", "172.16.3.4", "172.31.255.1",
            "nas.local", "box.lan", "nas", "[::1]", "fd12:3456::1", "fe80::1").forEach {
            assertTrue(it, LocalHosts.isLocalHost(it))
        }
        listOf("example.com", "8.8.8.8", "172.32.0.1", "100.64.0.1", "1.1.1.1", "2606:4700::1111", "300.1.1.1", "evil.local.example.com").forEach {
            assertFalse(it, LocalHosts.isLocalHost(it))
        }
        assertTrue(LocalHosts.allowedUrl("https://indexer.example.com/api"))
        assertTrue(LocalHosts.allowedUrl("http://192.168.1.20:3333"))
        assertFalse(LocalHosts.allowedUrl("http://indexer.example.com/api"))
        assertFalse(LocalHosts.allowedUrl("ftp://192.168.1.20"))
    }

    @Test
    fun connectionsRefusePlainHttpToTheInternet() {
        LocalHosts.requireSecure(URI("https://example.com/x"))
        LocalHosts.requireSecure(URI("http://127.0.0.1:8080/x"))
        assertThrows(java.io.IOException::class.java) { LocalHosts.requireSecure(URI("http://8.8.8.8/x")) }
        // a dedicated type, so callers never read the translated message (CF-62)
        fr.lillite.partage.core.i18n.Texts.locale = java.util.Locale.ENGLISH
        try {
            assertThrows(LocalHosts.PlainHttpRefused::class.java) { LocalHosts.requireSecure(URI("http://8.8.8.8/x")) }
        } finally { fr.lillite.partage.core.i18n.Texts.locale = java.util.Locale.FRANCE }
        LocalHosts.requireSecure(URI("http://www.gruk.org/server.met"))
        LocalHosts.requireSecure(URI("http://upd.emule-security.org/ipfilter.zip"))
        assertThrows(java.io.IOException::class.java) { LocalHosts.requireSecure(URI("http://gruk.org.evil.com/server.met")) }
        assertThrows(java.io.IOException::class.java) { LocalHosts.requireSecure(URI("http://example.com/server.met")) }
    }

    // LD-39: the forms that reach this device without looking like it
    @Test
    fun shortAnyAndNat64FormsAreLocal() {
        listOf("127.1", "0x7f.1", "0177.0.0.1", "2130706433", "10.1", "192.168.1", "0.0.0.0", "0", "::", "[::]").forEach {
            assertTrue(it, LocalHosts.isLocalHost(it))
        }
        listOf("64:ff9b::7f00:1", "64:ff9b::c0a8:101").forEach {
            assertTrue(it, LocalHosts.reachesLocal(java.net.InetAddress.getByName(it)))
            // plain HTTP rules unchanged: it leaves through the operator's NAT64 gateway
            assertFalse(it, LocalHosts.isLocalHost(it))
        }
        listOf("8.8.8.8", "134744072", "1.1", "64:ff9b::808:808", "0x8.0x8.0x8.0x8").forEach {
            assertFalse(it, LocalHosts.isLocalHost(it))
        }
        assertFalse(LocalHosts.reachesLocal(java.net.InetAddress.getByName("64:ff9b::808:808")))
        assertTrue(LocalHosts.isLocalAddress(java.net.InetAddress.getByName("0.0.0.0")))
    }
}
