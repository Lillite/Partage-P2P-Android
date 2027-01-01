package fr.lillite.partage.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class JournalTest {
    @Test
    fun secretsAreMasked() {
        assertEquals("webUiPassword=*** port=8080", Journal.redact("webUiPassword=hunter22 port=8080"))
        assertEquals("""{"apiKey":"***","url":"https://x"}""", Journal.redact("""{"apiKey":"abc123","url":"https://x"}"""))
        assertEquals("https://t.example/announce?passkey=***&x=1", Journal.redact("https://t.example/announce?passkey=deadbeef&x=1"))
        assertEquals("Cookie sid=***", Journal.redact("Cookie sid=0123abcd"))
    }

    /** A password may hold any sign: between quotes, all of it is masked. */
    @Test
    fun aWholeQuotedSecretIsMasked() {
        assertEquals("""proxyPassword="***", port=1""", Journal.redact("""proxyPassword="ab & cd, e;f}g'h\"i", port=1"""))
        assertEquals("""{"proxyPassword": "***", "port": 1}""", Journal.redact("""{"proxyPassword": "a b;c", "port": 1}"""))
        assertEquals("password='***' ok", Journal.redact("password='a \"b\" c' ok"))
        assertEquals("""password="***"""", Journal.redact("password=\"jamais refermé, ici"))
        assertEquals("""password="" ok""", Journal.redact("""password="" ok"""))
    }

    @Test
    fun aNameIsWrittenAsOne() {
        assertEquals("« Mon film.mkv »", Journal.hidden("Mon film.mkv"))
        assertEquals("« a \"b\" c d »", Journal.hidden("a «b» c\nd"))
        assertEquals("« ? »", Journal.hidden(null))
    }

    /** Diagnostic files are shared: a private tracker's passkey must never be in them. */
    @Test
    fun privateTrackerPasskeysAreMasked() {
        assertEquals("annonce https://flacs.example/***/announce : ok",
            Journal.redact("annonce https://flacs.example/0123456789abcdef0123456789abcdef/announce : ok"))
        assertEquals("udp://t.example:80/***/announce", Journal.redact("udp://t.example:80/a1B2c3D4e5F6a1B2c3D4e5F6a1B2/announce"))
        assertEquals("https://t.example/announce.php?pk=***&info=1", Journal.redact("https://t.example/announce.php?pk=s3cr3t&info=1"))
        assertEquals("https://t.example/a?authkey=***&torrent_pass=***", Journal.redact("https://t.example/a?authkey=abc&torrent_pass=def"))
        // A torrent id alone, short paths and ordinary words stay readable.
        val id = "0123456789abcdef0123456789abcdef01234567"
        assertEquals("Erreur du torrent $id", Journal.redact("Erreur du torrent $id"))
        assertEquals("https://apibay.org/q.php?q=ubuntu", Journal.redact("https://apibay.org/q.php?q=ubuntu"))
        assertEquals("monkey=3 key: x", Journal.redact("monkey=3 key: x"))
    }

    @Test
    fun writesRotatesAndKeepsATail() {
        val dir = Files.createTempDirectory("journal").toFile()
        Journal.open(dir, maxFileBytes = 2_000, files = 3)
        Journal.level = Journal.Level.INFO
        repeat(200) { Journal.i("Test", "ligne $it " + "x".repeat(40)) }
        Journal.d("Test", "invisible")
        Journal.flush()
        val files = Journal.files()
        assertTrue("rotation: ${files.map { it.name }}", files.size in 2..3)
        val all = files.joinToString("") { it.readText() }
        assertTrue(all.contains("ligne 199"))
        assertFalse(all.contains("invisible"))
        assertTrue(Journal.recent().last().contains("ligne 199"))
        Journal.clear()
        assertTrue(Journal.files().isEmpty())
    }
}

class JournalStructuredTest {
    private fun fresh(maxBytes: Long = 1_000_000, files: Int = 10): java.io.File {
        Journal.clear()
        val dir = Files.createTempDirectory("journal").toFile()
        Journal.open(dir, maxFileBytes = maxBytes, files = files)
        Journal.level = Journal.Level.INFO
        return dir
    }

    @Test
    fun linesAreJsonOnDiskAndReadableBack() {
        fresh()
        Journal.event(Journal.Level.INFO, "eMule Kad", "Contact \"ajouté\"\nligne 2", "id" to "t12", "!nom" to "Mon film.mkv")
        Journal.flush()
        val raw = Journal.files().first { it.name == "journal.log" }.readLines()
        assertTrue(raw.single().startsWith("{\"s\":"))
        val ev = Journal.Event.parse(raw.single())!!
        assertEquals("eMule Kad", ev.tag)
        assertEquals(Journal.Category.KAD, ev.category)
        assertEquals("Contact \"ajouté\"\nligne 2", ev.message)
        assertEquals(mapOf("id" to "t12", "!nom" to "Mon film.mkv"), ev.fields)
        assertEquals(Journal.session, ev.session)
        assertTrue(Journal.readable(Journal.files().first()).first().contains("eMule Kad: Contact"))
        assertTrue(Journal.recent().last().contains("{id=t12 nom=Mon film.mkv}"))
    }

    @Test
    fun sequenceGrowsAndBothClocksAreKept() {
        fresh()
        Journal.i("Appli", "a"); Journal.i("Appli", "b")
        val (a, b) = Journal.ring().takeLast(2)
        assertEquals(a.seq + 1, b.seq)
        assertTrue(b.mono >= a.mono && b.wall >= a.wall)
    }

    @Test
    fun burstsAreCountedNotRewritten() {
        fresh()
        repeat(1000) { Journal.w("eMule serveur", "Connexion refusée") }
        Journal.i("Appli", "autre")
        Journal.flush()
        val lines = Journal.files().flatMap { Journal.readable(it).toList() }
        assertEquals(1, lines.count { it.endsWith("eMule serveur: Connexion refusée") })
        assertTrue(lines.toString(), lines.any { "(répété 999 fois" in it })
    }

    @Test
    fun categoryLevelForALimitedTime() {
        fresh()
        Journal.d("eMule Kad", "caché")
        Journal.setLevel(Journal.Category.KAD, Journal.Level.DEBUG, 60_000)
        Journal.d("eMule Kad", "visible")
        Journal.d("BitTorrent", "toujours caché")
        Journal.setLevel(Journal.Category.KAD, Journal.Level.DEBUG, -1)
        Journal.d("eMule Kad", "expiré")
        val msgs = Journal.ring().map { it.message }
        assertTrue("visible" in msgs)
        assertFalse("caché" in msgs || "toujours caché" in msgs || "expiré" in msgs)
    }

    @Test
    fun detailGoesToItsOwnFiles() {
        val dir = fresh()
        Journal.level = Journal.Level.DEBUG
        Journal.d("BitTorrent", "détail"); Journal.i("BitTorrent", "principal")
        Journal.flush()
        assertTrue(java.io.File(dir, "detail.log").readText().contains("détail"))
        assertFalse(java.io.File(dir, "journal.log").readText().contains("détail"))
        Journal.level = Journal.Level.INFO
    }

    @Test
    fun rotatedFilesAreCompressedAndReadable() {
        fresh(maxBytes = 3_000, files = 4)
        repeat(300) { Journal.i("Test", "ligne $it " + "y".repeat(30)) }
        Journal.flush()
        val files = Journal.files()
        assertTrue(files.map { it.name }.toString(), files.any { it.name.endsWith(".gz") })
        assertTrue(files.size <= 4)
        val text = files.flatMap { Journal.readable(it).toList() }
        assertTrue(text.any { "ligne 299" in it })
    }

    @Test
    fun spansAndSlownessAreNoted() {
        fresh()
        Journal.span("BitTorrent", "ajout") { Thread.sleep(5) }
        Journal.span("BitTorrent", "métadonnées", slowMs = 1) { Thread.sleep(20) }
        val s = Journal.spans().first { it.name == "métadonnées" }
        assertEquals(1, s.slow)
        assertTrue(Journal.anomalies.value.any { it.kind == "lenteur" && it.key == "métadonnées" })
    }

    @Test
    fun repeatedErrorsAndReconnectLoopsBecomeAnomalies() {
        fresh()
        Journal.clearAnomalies()
        repeat(25) { Journal.e("Recherche", "Site $it en panne : HTTP 503"); Journal.i("Appli", "entre $it") }
        assertTrue(Journal.anomalies.value.toString(), Journal.anomalies.value.any { it.kind == "erreurs répétées" })
        repeat(12) { Journal.reconnect("serveur eD2k", "srv") }
        val loop = Journal.anomalies.value.single { it.kind == "boucle de reconnexion" }
        assertEquals(2, loop.count)
        assertTrue(Journal.counters().values.any { it.containsKey("anomalies") })
    }

    @Test
    fun actionsKeepTheLast200() {
        repeat(250) { Journal.action("bouton $it") }
        val a = Journal.actions()
        assertEquals(200, a.size)
        assertTrue(a.last().endsWith("bouton 249"))
    }

    @Test
    fun categoriesFromTags() {
        assertEquals(Journal.Category.ED2K_SERVERS, Journal.Category.of("eMule serveur"))
        assertEquals(Journal.Category.ED2K, Journal.Category.of("eMule client"))
        assertEquals(Journal.Category.SITES, Journal.Category.of("Cardigann"))
        assertEquals(Journal.Category.NETWORK, Journal.Category.of("Réseaux"))
        assertEquals(Journal.Category.CHAT, Journal.Category.of("Messages"))
        assertEquals(Journal.Category.APP, Journal.Category.of("Service"))
    }
}
