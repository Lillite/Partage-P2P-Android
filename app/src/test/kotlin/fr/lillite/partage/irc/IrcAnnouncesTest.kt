package fr.lillite.partage.irc

import fr.lillite.partage.ed2k.SecretSealer
import fr.lillite.partage.search.irc.AutodlAnnounces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.File
import java.nio.file.Files

/**
 * LF-21 and LF-22: the sealed sources and the listeners that follow them, with a neutral example
 * definition (no real tracker) and a fake listener in place of the IRC connection.
 */
class IrcAnnouncesTest {
    private object Turned : SecretSealer {
        override fun seal(plain: ByteArray) = ByteArray(plain.size) { (plain[it].toInt() xor 0x5a).toByte() }

        override fun open(sealed: ByteArray) = seal(sealed)
    }

    private val definition = """
        <?xml version="1.0"?>
        <trackerinfo type="ex" shortName="EX" longName="Exemple" siteName="tracker.example">
          <settings><passkey/></settings>
          <servers><server network="ExempleNet" serverNames="irc.example" channelNames="#annonces" announcerNames="Robot"/></servers>
          <parseinfo>
            <linepatterns>
              <extract>
                <regex value="^New: (.+) - ([\d.]+ [KMGT]iB) - https://tracker.example/t/(\d+)$"/>
                <vars><var name="torrentName"/><var name="torrentSize"/><var name="${'$'}id"/></vars>
              </extract>
            </linepatterns>
            <linematched>
              <var name="torrentUrl"><string value="https://tracker.example/dl/"/><var name="${'$'}id"/><string value="/"/><var name="passkey"/></var>
            </linematched>
          </parseinfo>
        </trackerinfo>
    """.trimIndent()

    private val dir: File = Files.createTempDirectory("irc").toFile()
    private val file = File(dir, "irc-annonces.bin")
    private val key = "cle-secrete-0123456789"

    @Test
    fun aChangeThatCannotBeWrittenIsUndone() {
        var full = false
        val sealer = object : SecretSealer {
            override fun seal(plain: ByteArray) = if (full) throw java.io.IOException("No space left on device") else Turned.seal(plain)

            override fun open(sealed: ByteArray) = Turned.open(sealed)
        }
        val s = IrcAnnounceStore(file, sealer)
        val a = IrcFeed.from("a", definition, "partage1234").getOrThrow()
        s.save(a)
        full = true
        assertTrue(runCatching { s.save(a.copy(enabled = true)) }.isFailure)
        assertEquals(a, s.feed("a"))
        assertTrue(runCatching { s.save(a.copy(id = "b")) }.isFailure)
        assertEquals(listOf("a"), s.feeds().map { it.id })
        assertTrue(runCatching { s.remove("a") }.isFailure)
        assertEquals("on peut réessayer", listOf("a"), s.feeds().map { it.id })
        full = false
        s.remove("a")
        assertEquals(0, IrcAnnounceStore(file, sealer).feeds().size)
    }

    @Test
    fun aSourceComesBackWholeAndNothingIsInPlain() {
        val made = IrcFeed.from("a", definition, "partage1234").getOrThrow()
        assertEquals("irc.example", made.host)
        assertEquals(listOf("#annonces"), made.channels)
        assertEquals(listOf("Robot"), made.announcers)
        assertFalse("une source neuve attend ses réglages", made.enabled)
        assertEquals(listOf("passkey"), made.missing())
        val f = made.copy(enabled = true, options = mapOf("passkey" to key), nickServPassword = "mot-de-passe-ns", match = "*.1080p.*", minSizeMb = 100)
        IrcAnnounceStore(file, Turned).save(f)
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("rien en clair sur le disque", key in raw || "mot-de-passe-ns" in raw || "trackerinfo" in raw)
        assertEquals(f, IrcAnnounceStore(file, Turned).feed("a"))
        IrcAnnounceStore(file, Turned).remove("a")
        assertTrue(IrcAnnounceStore(file, Turned).feeds().isEmpty())
    }

    @Test
    fun anUnreadableFileStartsEmpty() {
        file.writeBytes(byteArrayOf(1, 2, 3))
        assertTrue(IrcAnnounceStore(file, Turned).feeds().isEmpty())
    }

    @Test
    fun aPassingKeystoreErrorLosesNoSource() {
        fun feed(id: String) = IrcFeed.from(id, definition, "partage1234").getOrThrow()
        IrcAnnounceStore(file, Turned).save(feed("a"))
        var down = true
        val store = IrcAnnounceStore(file, object : SecretSealer {
            override fun seal(plain: ByteArray) = Turned.seal(plain)

            override fun open(sealed: ByteArray) = if (down) error("Keystore occupé") else Turned.open(sealed)
        })
        assertTrue(store.feeds().isEmpty())
        down = false
        store.save(feed("b"))
        assertEquals(listOf("a", "b"), IrcAnnounceStore(file, Turned).feeds().map { it.id })
    }

    private class Fake(val feed: IrcFeed, val parser: AutodlAnnounces, val on: (AutodlAnnounces.Announce) -> Unit) : Closeable {
        var closed = false

        override fun close() {
            closed = true
        }

        fun line(s: String) = parser.onLine(s)?.let(on)
    }

    @Test
    fun listenersFollowTheSourcesTheKillSwitchAndTheFilters() {
        val store = IrcAnnounceStore(file, Turned)
        val base = IrcFeed.from("a", definition, "partage1234").getOrThrow()
        store.save(base.copy(enabled = true))
        var blocked: String? = null
        val fakes = ArrayList<Fake>()
        val added = ArrayList<String>()
        var fail = false
        val service = IrcAnnounces(store, { blocked }, add = { _, a ->
            if (fail) error("refusé par ${a.torrentUrl}")
            added += a.torrentUrl
        }, client = { f, p, on, _ -> Fake(f, p, on).also { fakes += it } })

        service.apply()
        assertTrue("sans sa passkey, la source ne démarre pas", fakes.isEmpty())

        store.save(base.copy(enabled = true, options = mapOf("passkey" to key), match = "*.1080p.*", minSizeMb = 100))
        service.apply()
        assertEquals(1, fakes.size)
        assertTrue(service.isRunning("a"))

        fakes[0].line("New: Film.2026.1080p.WEB - 2.5 GiB - https://tracker.example/t/42")
        assertEquals(listOf("https://tracker.example/dl/42/$key"), added)
        fakes[0].line("New: Film.2026.720p.WEB - 2.5 GiB - https://tracker.example/t/43")
        fakes[0].line("New: Court.1080p.WEB - 10 MiB - https://tracker.example/t/44")
        assertEquals("les filtres de nom et de taille écartent les deux autres", 1, added.size)
        fail = true
        fakes[0].line("New: Autre.1080p.WEB - 1.0 GiB - https://tracker.example/t/45")
        val log = service.log("a").joinToString("\n") { it.text }
        assertTrue(log, "Ajoutée : Film.2026.1080p.WEB" in log && "Écartée par les filtres : Court.1080p.WEB" in log)
        assertTrue(log, "Pas ajoutée : Autre.1080p.WEB" in log)
        assertFalse("la passkey n'est jamais dans le journal", key in log)

        // a change restarts the listener with the new settings
        store.save(store.feed("a")!!.copy(match = ""))
        service.apply()
        assertTrue(fakes[0].closed)
        assertEquals(2, fakes.size)

        // the kill switch stops it, its return starts it again
        blocked = "VPN coupé"
        service.apply()
        assertTrue(fakes[1].closed)
        assertFalse(service.isRunning("a"))
        assertTrue(service.log("a").last().text.contains("VPN coupé"))
        blocked = null
        service.apply()
        assertEquals(3, fakes.size)

        // turned off by its switch
        store.save(store.feed("a")!!.copy(enabled = false))
        service.apply()
        assertTrue(fakes[2].closed)
        service.close()
    }

    @Test
    fun autoAddOffOnlyWritesTheAnnounce() {
        val store = IrcAnnounceStore(file, Turned)
        store.save(IrcFeed.from("a", definition, "p").getOrThrow().copy(enabled = true, autoAdd = false, options = mapOf("passkey" to key)))
        val fakes = ArrayList<Fake>()
        val added = ArrayList<String>()
        val service = IrcAnnounces(store, { null }, add = { _, a -> added += a.torrentUrl }, client = { f, p, on, _ -> Fake(f, p, on).also { fakes += it } })
        service.apply()
        fakes[0].line("New: Film.1080p - 2.5 GiB - https://tracker.example/t/42")
        assertTrue(added.isEmpty())
        assertTrue(service.log("a").any { it.text == "Annonce (ajout automatique coupé) : Film.1080p" })
    }
}
