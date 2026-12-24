package fr.lillite.partage

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.services.storage.TestStorage
import fr.lillite.partage.bittorrent.i2p.Bencode
import fr.lillite.partage.irc.IrcFeed
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * LF-21 and LF-22: a source of IRC announces made from a neutral example definition (no real
 * tracker), heard on a fake IRC server on the phone, its announce fetched from a fake site with the
 * passkey and added; the page, the editor (the passkey never shown again) and the log, which never
 * holds the passkey. Captures light and dark go with the CI reports.
 */
@RunWith(AndroidJUnit4::class)
class AnnoncesIrcEcranTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(AutorisationsAccordees())
        .around(AssistantDejaVu())
        .around(compose)

    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PartageApp
    private val vm get() = ViewModelProvider(compose.activity)[MainViewModel::class.java]
    private val ctx get() = compose.activity

    private companion object {
        const val CRLF = "\r\n"
    }

    private val key = "cle-essai-0123456789abcdef"
    private val name = "Essai.Annonce.IRC.1080p"

    private fun definition() = """
        <?xml version="1.0"?>
        <trackerinfo type="ex" shortName="EX" longName="Exemple" siteName="tracker.example">
          <settings><passkey/></settings>
          <servers><server network="ExempleNet" serverNames="irc.example" channelNames="#annonces" announcerNames="Robot"/></servers>
          <parseinfo>
            <linepatterns>
              <extract>
                <regex value="^New: (.+) - ([\d.]+ [KMGT]iB) - (http://[^/]+/)t/(\d+)$"/>
                <vars><var name="torrentName"/><var name="torrentSize"/><var name="${'$'}base"/><var name="${'$'}id"/></vars>
              </extract>
            </linepatterns>
            <linematched>
              <var name="torrentUrl"><var name="${'$'}base"/><string value="dl/"/><var name="${'$'}id"/><string value="/"/><var name="passkey"/></var>
            </linematched>
          </parseinfo>
        </trackerinfo>
    """.trimIndent()

    private fun attendre(etape: String, attendu: SemanticsMatcher, ms: Long = 20_000) {
        runCatching { compose.waitUntil(ms) { compose.onAllNodes(attendu, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() } }
            .onFailure { throw AssertionError("$etape : ${attendu.description} absent après ${ms / 1000} s", it) }
        compose.waitForIdle()
    }

    private fun capturer(nom: String) {
        compose.waitForIdle()
        val image = compose.onAllNodes(isRoot()).onFirst().captureToImage().asAndroidBitmap()
        assertTrue("capture vide : $nom", image.width > 0 && image.height > 0)
        TestStorage().openOutputFile("captures/$nom.png").use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun deuxThemes(nom: String) {
        app.prefs.update { it.copy(theme = "light") }
        capturer("$nom-clair")
        app.prefs.update { it.copy(theme = "dark") }
        capturer("$nom-sombre")
    }

    /** A site that serves one small .torrent for any path, and keeps the paths asked. */
    private fun site(asked: MutableList<String>): ServerSocket {
        val torrent = Bencode.encode(mapOf("info" to mapOf("name" to name, "piece length" to 16384, "pieces" to ByteArray(20), "length" to 1000L)))
        val s = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                c.use {
                    val head = it.getInputStream().bufferedReader().readLine().orEmpty()
                    asked += head.split(' ').getOrElse(1) { "" }
                    val out = it.getOutputStream()
                    val reply = listOf("HTTP/1.1 200 OK", "Content-Type: application/x-bittorrent", "Content-Length: ${torrent.size}", "Connection: close", "", "")
                    out.write(reply.joinToString(CRLF).toByteArray())
                    out.write(torrent)
                    out.flush()
                }
            }
        }
        return s
    }

    /** An IRC server that welcomes, confirms the join and has « Robot » announce once on #annonces. */
    private fun irc(sitePort: Int): ServerSocket {
        val s = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    c.use {
                        val out = it.getOutputStream().bufferedWriter()
                        var nick = "x"
                        fun send(l: String) {
                            out.write(l + CRLF)
                            out.flush()
                        }
                        it.getInputStream().bufferedReader().forEachLine { l ->
                            when {
                                l.startsWith("NICK ") -> nick = l.removePrefix("NICK ").trim()

                                l.startsWith("USER ") -> send(":irc.example 001 $nick :Bienvenue")

                                l.startsWith("JOIN #annonces") -> {
                                    send(":$nick!u@h JOIN #annonces")
                                    send(":Robot!r@h PRIVMSG #annonces :New: $name - 1.0 MiB - http://127.0.0.1:$sitePort/t/42")
                                }

                                l.startsWith("PING") -> send("PONG :x")
                            }
                        }
                    }
                }
            }
        }
        return s
    }

    @Test
    fun sourceAnnonceAjouteeEditionEtJournal() {
        val avant = app.prefs.settings.value
        var engines: Engines? = null
        compose.runOnUiThread { engines = vm.engines }
        val asked = Collections.synchronizedList(ArrayList<String>())
        val site = site(asked)
        val irc = irc(site.localPort)
        try {
            app.prefs.update { it.copy(bittorrent = true) }
            runCatching { compose.waitUntil(60_000) { engines!!.torrent.isRunning } }
                .onFailure { throw AssertionError("BitTorrent pas démarré après 60 s", it) }
            val feed = IrcFeed.from("essai-irc", definition(), "partage1234").getOrThrow().copy(
                enabled = true, host = "127.0.0.1", port = irc.localPort, tls = false, options = mapOf("passkey" to key), category = "irc-essai",
            )
            engines!!.ircStore.save(feed)
            engines!!.applyIrc()

            compose.runOnUiThread { vm.openSettings("bt-irc") }
            attendre("page des annonces", hasTestTag("irc-annonces"))
            attendre("source à l'écoute", hasText(ctx.getString(R.string.irc_annonces_connectee)), ms = 30_000)
            runCatching { compose.waitUntil(30_000) { engines!!.torrent.torrents.value.any { it.name == name } } }
                .onFailure { throw AssertionError("annonce pas ajoutée : ${engines!!.ircAnnounces.log("essai-irc").joinToString { it.text }}", it) }
            assertTrue("le .torrent est demandé avec la passkey : $asked", asked.any { it == "/dl/42/$key" })
            deuxThemes("annonces-irc")

            compose.onNode(hasTestTag("irc-annonce-modifier"), useUnmergedTree = true).performClick()
            attendre("édition", hasTestTag("irc-annonce-edition"))
            assertTrue("la passkey n'est jamais réaffichée", compose.onAllNodes(hasText(key, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
            attendre("valeur gardée", hasText(ctx.getString(R.string.irc_annonces_secret_garde)))
            deuxThemes("annonces-irc-edition")
            compose.onNode(hasTestTag("irc-annonce-retour"), useUnmergedTree = true).performClick()

            attendre("liste", hasTestTag("irc-annonce-journal"))
            compose.onNode(hasTestTag("irc-annonce-journal"), useUnmergedTree = true).performClick()
            attendre("journal", hasText(ctx.getString(R.string.irc_journal_ajoutee, name), substring = true))
            val log = engines!!.ircAnnounces.log("essai-irc").joinToString("\n") { it.text }
            assertTrue("la passkey n'est jamais dans le journal : $log", key !in log)
            deuxThemes("annonces-irc-journal")
        } finally {
            engines?.torrent?.torrents?.value?.filter { it.name == name }?.forEach { runCatching { engines!!.torrent.remove(it.id, true) } }
            engines?.ircStore?.remove("essai-irc")
            engines?.applyIrc()
            irc.close()
            site.close()
            app.prefs.update { avant }
        }
    }
}
