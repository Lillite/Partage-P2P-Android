package fr.lillite.partage.core.trackers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerUrlTest {
    private fun url(s: String) = TrackerUrl.parse(s)?.url

    @Test fun canonicalSpelling() {
        assertEquals("udp://tracker.opentrackr.org:1337/announce", url("UDP://Tracker.OpenTrackr.org:1337/announce/"))
        assertEquals("udp://open.stealth.si:80/announce", url("udp://open.stealth.si:80"))
        assertEquals("http://tracker.example.org:80/announce", url("http://tracker.example.org/announce"))
        assertEquals("https://tracker.example.org:443/announce", url("https://tracker.example.org"))
        assertEquals("wss://tracker.openwebtorrent.com:443", url("wss://tracker.openwebtorrent.com"))
        assertEquals("wss://tracker.openwebtorrent.com:443/announce", url("wss://tracker.openwebtorrent.com:443/announce"))
        assertEquals("http://tracker.example.org:80/a", url("  http://tracker.example.org//a  "))
        assertEquals("udp://tracker.example.org:6969/announce", url("﻿udp://tracker.example.org.:6969/announce # commentaire"))
    }

    @Test fun udpIgnoresThePathHttpDoesNot() {
        assertEquals(TrackerUrl.parse("udp://t.example.org:6969/announce")!!.key, TrackerUrl.parse("udp://t.example.org:6969/a")!!.key)
        assertTrue(TrackerUrl.parse("http://t.example.org:80/announce")!!.key != TrackerUrl.parse("http://t.example.org:80/a")!!.key)
    }

    @Test fun internationalNamesAndIpv6() {
        assertEquals("udp://xn--bcher-kva.example:6969/announce", url("udp://bücher.example:6969/announce"))
        assertEquals("udp://[2a04:ac00:1:3dd8::1:2710]:2710/announce", url("udp://[2A04:AC00:1:3DD8:0:0:1:2710]:2710/announce"))
        assertTrue(TrackerUrl.parse("udp://[2a04:ac00:1:3dd8::1:2710]:2710/announce")!!.ipv6Literal)
        assertTrue(TrackerUrl.parse("udp://93.158.213.92:6969/announce")!!.ipv4Literal)
    }

    @Test fun families() {
        assertEquals(TrackerFamily.I2P_HTTP, TrackerUrl.parse("http://opentracker.dg2.i2p/a")!!.family)
        assertEquals(TrackerFamily.I2P_UDP, TrackerUrl.parse("udp://opentracker.dg2.i2p:6969/a")!!.family)
        assertEquals(TrackerFamily.YGGDRASIL, TrackerUrl.parse("http://[21b:32e5:aa21:22b9:5ac0:58ef:ef75:3f0e]:80/announce")!!.family)
        assertEquals(TrackerFamily.WS, TrackerUrl.parse("ws://hub.bugout.link:80/announce")!!.family)
        assertEquals(TrackerFamily.HTTPS, TrackerUrl.parse("https://tracker.example.org/announce")!!.family)
    }

    @Test fun refused() {
        assertNull(url("magnet:?xt=urn:btih:abc"))
        assertNull(url("ftp://tracker.example.org/announce"))
        assertNull(url("udp://:6969/announce"))
        assertNull(url("udp://tracker.example.org:70000/announce"))
        assertNull(url("http://user:pw@tracker.example.org/announce"))
        assertNull(url("http://tracker.example.org/announce?foo=bar"))
        assertNull(url("http://tracker.example.org/announce with space"))
        assertNull(url("udp://" + "a".repeat(300) + ".org:1/announce"))
        assertNull(url("udp://tracker:6969/announce"))
        // Private sites: personal key in the address, whatever the domain.
        assertNull(url("https://tracker.example.org/announce.php?passkey=0123456789abcdef0123456789abcdef"))
        assertNull(url("https://tracker.example.org/0123456789abcdef0123456789abcdef/announce"))
    }

    @Test fun yggdrasilRange() {
        assertTrue(TrackerUrl.isYggdrasil("[200:1::1]"))
        assertTrue(TrackerUrl.isYggdrasil("[3ff:1::1]"))
        assertFalse(TrackerUrl.isYggdrasil("[2a04:ac00::1]"))
        assertFalse(TrackerUrl.isYggdrasil("tracker.example.org"))
    }

    @Test fun webTorrentPathDoesNotSplitAServer() {
        assertEquals(TrackerUrl.parse("wss://tracker.openwebtorrent.com")!!.key, TrackerUrl.parse("wss://tracker.openwebtorrent.com:443/announce")!!.key)
    }

    @Test fun knownI2pNamesBecomeB32() {
        assertEquals("http://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p:80/a", url("http://opentracker.dg2.i2p/a"))
        assertEquals(
            TrackerUrl.parse("udp://opentracker.dg2.i2p:6969/a")!!.key,
            TrackerUrl.parse("udp://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p:6969/")!!.key,
        )
    }
}
