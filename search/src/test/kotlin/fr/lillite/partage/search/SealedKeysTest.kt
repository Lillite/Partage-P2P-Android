package fr.lillite.partage.search

import fr.lillite.partage.search.cardigann.CardigannCatalog
import fr.lillite.partage.search.media.MediaKeys
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Une erreur passagère du Keystore au lancement ne fait plus perdre les clés, adresses et accès déjà enregistrés. */
class SealedKeysTest {
    private val dir: File = Files.createTempDirectory("cles").toFile()
    private var down = false

    private fun mask(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x5a).toByte() }

    /** En panne, le Keystore ne scelle pas plus qu'il n'ouvre. */
    private fun seal(b: ByteArray) = if (down) error("Keystore occupé") else mask(b)

    private fun open(b: ByteArray) = if (down) error("Keystore occupé") else mask(b)

    /** Lancement pendant la panne, puis retour à la normale. */
    private fun <T> startedWhileDown(start: () -> T): T {
        down = true
        return start().also { down = false }
    }

    @Test fun mediaKeysSurvive() {
        fun keys() = MediaKeys(File(dir, "cles-medias.bin")).apply { init(::seal, ::open) }
        keys().set("tmdb", "ancienne")
        val k = startedWhileDown { keys() }
        assertEquals("relue dès que possible", "ancienne", k["tmdb"])
        k.set("tvdb", "neuve")
        assertEquals(mapOf("tmdb" to "ancienne", "tvdb" to "neuve"), keys().keys.value)
    }

    @Test fun aWriteDuringTheErrorLeavesTheFileAlone() {
        fun keys() = MediaKeys(File(dir, "cles-medias.bin")).apply { init(::seal, ::open) }
        keys().set("tmdb", "ancienne")
        startedWhileDown { keys().apply { set("tvdb", "perdue") } }
        assertEquals("ancienne", keys()["tmdb"])
        assertEquals(listOf("cles-medias.bin"), dir.list()!!.toList())
    }

    @Test fun siteKeysSurvive() {
        fun catalog() = CardigannCatalog(File(dir, "cardigann")).apply { initSecrets(::seal, ::open) }
        catalog().setSecret("un", "cle", "ancienne")
        startedWhileDown { catalog() }.setSecret("deux", "cle", "neuve")
        assertEquals(setOf("un", "deux"), catalog().secrets.value.keys)
    }

    @Test fun privateFeedAddressesSurvive() {
        val url = "https://tracker.example/rss.php?passkey=0123456789abcdef0123456789abcdef"
        fun rss() = RssAutomation(File(dir, "rss.json")).apply { initSecrets(::seal, ::open) }
        val feed = rss().addFeed(url, "Privé")
        val a = startedWhileDown { rss() }
        a.addFeed(url.replace("tracker", "autre"), "Autre")
        assertEquals(url, a.realUrl(feed))
        assertEquals(url, rss().realUrl(feed))
    }

    @Test fun aClearAddressStaysUntilItIsSealed() {
        val url = "https://tracker.example/rss.php?passkey=0123456789abcdef0123456789abcdef"
        val file = File(dir, "rss.json")
        file.writeText("""{"feeds":[{"url":"$url","name":"Ancien"}]}""")
        fun rss() = RssAutomation(file).apply { initSecrets(::seal, ::open) }
        val a = startedWhileDown { rss() }
        assertEquals("pas encore scellée, pas perdue", url, a.realUrl(a.feeds.single()))
        assertEquals(url, rss().run { realUrl(feeds.single()) })
        assertEquals("scellée au lancement suivant", false, file.readText().contains("passkey"))
        assertEquals(url, rss().run { realUrl(feeds.single()) })
    }

    @Test fun siteAccessSurvives() {
        val file = File(dir, "acces.bin")
        SiteAccess.init(file, ::seal, ::open)
        SiteAccess.save("ancien.example", "a=1", "Agent")
        SiteAccess.forget("ancien.example")
        SiteAccess.save("garde.example", "b=2", "Agent")
        val saved = file.readBytes()
        SiteAccess.forget("garde.example")
        file.writeBytes(saved)
        startedWhileDown { SiteAccess.init(file, ::seal, ::open) }
        SiteAccess.save("neuf.example", "c=3", "Agent")
        assertEquals(setOf("garde.example", "neuf.example"), SiteAccess.sites.value.map { it.host }.toSet())
        SiteAccess.forget("garde.example")
        SiteAccess.forget("neuf.example")
    }
}
