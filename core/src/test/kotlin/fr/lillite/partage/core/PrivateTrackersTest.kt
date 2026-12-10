package fr.lillite.partage.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateTrackersTest {
    @Test fun knownPrivateSitesAndTheirAnnounceHosts() {
        assertTrue(PrivateTrackers.domains.size > 400)
        assertTrue(PrivateTrackers.isPrivateTracker("https://tracker.torrentleech.org/a/announce"))
        assertTrue(PrivateTrackers.isPrivateTracker("https://flacsfor.me/announce"))
        assertTrue(PrivateTrackers.isPrivateTracker("http://please.passthe.tea/announce"))
        assertTrue(PrivateTrackers.isPrivateTracker("https://www.hdbits.org/announce.php"))
        assertTrue(PrivateTrackers.isPrivateTracker("udp://tracker.hdbits.org:2710/announce"))
    }

    @Test fun personalKeyOfAnUnknownPrivateSite() {
        assertTrue(PrivateTrackers.isPrivateTracker("https://tracker.inconnu.example/announce.php?passkey=0123456789abcdef0123456789abcdef"))
        assertTrue(PrivateTrackers.isPrivateTracker("https://t.inconnu.example/0123456789abcdef0123456789abcdef/announce"))
        assertTrue(PrivateTrackers.isPrivateTracker("https://t.inconnu.example/announce/a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6"))
    }

    @Test fun publicTrackersStayPublic() {
        listOf(
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "https://tracker.gbitt.info:443/announce",
            "http://tracker.files.fm:6969/announce",
            "wss://tracker.openwebtorrent.com",
            "udp://exodus.desync.com:6969/announce",
            "http://bttracker.debian.org:6969/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "http://nyaa.tracker.wf:7777/announce",
            "not a url",
        ).forEach { assertFalse(it, PrivateTrackers.isPrivateTracker(it)) }
    }

    @Test fun flagOrAnyPrivateTracker() {
        assertTrue(PrivateTrackers.isPrivate(true, emptyList()))
        assertTrue(PrivateTrackers.isPrivate(false, listOf("udp://tracker.opentrackr.org:1337/announce", "https://landof.tv/abc/announce")))
        assertFalse(PrivateTrackers.isPrivate(false, listOf("udp://tracker.opentrackr.org:1337/announce")))
    }

    @Test fun subDomainOfAPublicSuffixIsNotEnough() {
        // « org » or « co.uk » alone never match: only a listed domain or its sub-domains.
        assertFalse(PrivateTrackers.isKnownPrivateHost("org"))
        assertFalse(PrivateTrackers.isKnownPrivateHost("example.org"))
    }

    @Test fun addressesJavaRejectsAreStillRead() {
        // « _ » in a host, spaces: java.net.URI gives no host, the check must not stop there
        assertTrue(PrivateTrackers.isPrivateTracker("https://tracker_1.torrentleech.org/a/announce"))
        assertTrue(PrivateTrackers.isPrivateTracker("http://tracker_x.example.org/announce?passkey=0123456789abcdef0123"))
        assertTrue(PrivateTrackers.isPrivateTracker("http://bad host/0123456789abcdef0123456789abcdef/announce"))
        assertFalse(PrivateTrackers.isPrivateTracker("udp://open_tracker.example.org:1337/announce"))
        assertTrue(PrivateTrackers.hostOf("http://a_b.Example.org:80/x") == "a_b.example.org")
    }
}
