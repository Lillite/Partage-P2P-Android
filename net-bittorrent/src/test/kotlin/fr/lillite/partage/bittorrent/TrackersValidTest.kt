package fr.lillite.partage.bittorrent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** LF-7, LF-8: the tracker addresses the editor and « Remplacer les trackers » accept. */
class TrackersValidTest {
    @Test fun defaultPortsAreValidExceptForUdp() {
        for (ok in listOf("https://c.example/announce", "http://c.example/announce", "wss://c.example", "udp://b.example:2/announce", "http://c.example:8080/a")) {
            assertTrue(ok, Trackers.valid(ok))
        }
        for (bad in listOf("udp://b.example/announce", "javascript:x", "ftp://c.example/a", "https:///announce", "udp://b.example:0/a", "https://c.example:70000/a")) {
            assertFalse(bad, Trackers.valid(bad))
        }
    }
}
