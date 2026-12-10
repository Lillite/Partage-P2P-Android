package fr.lillite.partage.core.trackers

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackerListsTest {
    @Test fun plainListWithBlankLinesCommentsAndWindowsEndings() {
        val text = "﻿# liste\r\nudp://a.example:1/announce\r\n\r\nhttp://b.example:80/announce # bon\r\n"
        assertEquals(listOf("udp://a.example:1/announce", "http://b.example:80/announce"), TrackerLists.parseLines(text))
    }

    @Test fun aria2Commas() {
        assertEquals(listOf("udp://a.example:1/announce", "udp://b.example:2/announce"), TrackerLists.parseLines("udp://a.example:1/announce,udp://b.example:2/announce"))
    }

    @Test fun htmlPage() {
        val html = "<pre><code>udp://a.example:1337/announce<br>http&#58;//b.example:80/announce</code></pre><a href=\"https://c.example/x\">x</a>"
        assertEquals(listOf("udp://a.example:1337/announce", "http://b.example:80/announce", "https://c.example/x"), TrackerLists.parseHtml(html))
    }

    @Test fun ngosangBlacklist() {
        val text = """
            udp://tracker.dler.com:6969/announce # duplicate of udp://tracker.dler.org:6969/announce
            http://tracker2.postman.i2p/announce.php # registered torrents
            udp://torrent.tracker.durukanbal.com:6969/announce # fake seeds
            https://tr.highstar.shop:443/announce # detected by antivirus software
            udp://tracker.breizh.pm:6969/announce # requested by sysadmin
            udp://anidex.moe:6969/announce # malfunction
        """.trimIndent()
        val l = TrackerLists.parseBlacklist(text, "x")
        assertEquals(
            listOf(TrackerLists.Verdict.ALIAS, TrackerLists.Verdict.REGISTERED_ONLY, TrackerLists.Verdict.HARMFUL, TrackerLists.Verdict.HARMFUL, TrackerLists.Verdict.OPT_OUT, TrackerLists.Verdict.BROKEN),
            l.map { it.verdict },
        )
        assertEquals("udp://tracker.dler.org:6969/announce", l[0].aliasOf)
    }

    @Test fun xiu2SectionsAndBareLists() {
        val text = "# Error / 错误(故障)\nudp://a.example:1/announce\n# Suspicious / 可疑(恶意)\nhttp://b.example:6970/announce\n"
        val l = TrackerLists.parseBlacklist(text, "x")
        assertEquals(listOf(TrackerLists.Verdict.BROKEN, TrackerLists.Verdict.HARMFUL), l.map { it.verdict })
        assertEquals(TrackerLists.Verdict.BROKEN, TrackerLists.parseBlacklist("udp://c.example:1/announce", "mauvais (AT_bad)").single().verdict)
    }
}
