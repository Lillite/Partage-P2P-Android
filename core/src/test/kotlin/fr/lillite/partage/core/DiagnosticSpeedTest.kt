package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JD-31, JD-32: the journal of several days is cleaned fast enough to be sent, whatever the
 * number of torrents and shared files, and cleaning on several threads hides as much as on one.
 * Before JD-31, 20 000 lines with 3 000 private values took more than half a minute (1.9 ms a
 * line); the budget below leaves room for a slow machine without letting that come back.
 */
class DiagnosticSpeedTest {
    private val names = List(3_000) { i -> "Torrent ${i % 97} Saison ${i % 9} Épisode $i 1080p x265-GRP${i % 13}" }

    private fun journal(lines: Int): List<String> {
        val r = java.util.Random(42)
        return List(lines) { i ->
            val ip = "${r.nextInt(223) + 1}.${r.nextInt(255)}.${r.nextInt(255)}.${r.nextInt(255)}"
            val name = names[r.nextInt(names.size)]
            val msg = when (i % 6) {
                0 -> "f15ae8 ()[0.0.0.0:0-v1] received DHT peers: ${r.nextInt(80)} {alerte=dht_reply}"
                1 -> "Pair $ip:${r.nextInt(65535)} connecté · infohash ${"%016x".format(r.nextLong())}${"%016x".format(r.nextLong())}"
                2 -> "« $name » : 45,2 % · 34 pairs"
                3 -> "Annonce https://tracker.example${i % 50}.org:443/announce : 120 pairs"
                4 -> "Écrit /storage/emulated/0/Download/Partage/$name.mkv"
                else -> "Serveur eD2k $ip:4661 : ID haute ${3_000_000_000L + i}"
            }
            val fields = if (i % 4 == 0) mapOf("!nom" to "Secret $i", "pairs" to "${r.nextInt(80)}") else emptyMap()
            Journal.Event("abc123", i.toLong(), 1_797_000_000_000L + i, 60, i.toLong(), Journal.Level.DEBUG, "BitTorrent DHT", "SessionManager-alertsLoop", msg, fields, null).json()
        }
    }

    private fun clean(lines: List<String>, threads: Int): List<String> {
        val scrubber = ReportScrubber(names + listOf("Up", "12", "é"))
        val mask = PrivateMask(listOf("tracker.example7.org", "MonSite"))
        val out = ArrayList<String>()
        OrderedLines.map(
            lines.iterator(),
            turn = { l -> listOf(mask.mask(Journal.Event.parse(l)?.let(scrubber::scrub) ?: scrubber.scrub(l))) },
            emit = { out += it },
            first = { l -> if (l.contains("\"!")) Journal.Event.parse(l)?.let(scrubber::learn) },
            threads = threads,
        )
        return out
    }

    @Test fun aJournalOfSeveralDaysIsCleanedFast() {
        val lines = journal(20_000)
        clean(lines.take(2_000), 1)
        val start = System.nanoTime()
        val out = clean(lines, 1)
        val ms = (System.nanoTime() - start) / 1_000_000
        println("Mesure JD-31 : 20 000 lignes, 3 000 valeurs privées, nettoyées en $ms ms sur un fil")
        assertEquals(20_000, out.size)
        assertTrue("nettoyage trop lent : $ms ms", ms < 8_000)
    }

    @Test fun severalThreadsHideAsMuchAsOne() {
        val lines = journal(6_000)
        val one = clean(lines, 1)
        val four = clean(lines, 4)
        val numbers = Regex("""(privé|IP|empreinte|ID|texte|fichier|email)-\d+""")
        assertEquals(one.map { numbers.replace(it, "$1-#") }, four.map { numbers.replace(it, "$1-#") })
        four.forEach { l ->
            assertFalse(l, Regex("""Secret \d+|Torrent \d+ Saison|\d+\.\d+\.\d+\.\d+:\d{2,5}|tracker\.example7\.org""").containsMatchIn(l.replace("0.0.0.0:0", "")))
        }
    }
}
