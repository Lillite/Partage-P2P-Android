package fr.lillite.partage.bittorrent

import fr.lillite.partage.bittorrent.qbtapi.QbtHooks
import fr.lillite.partage.core.EngineStatus
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.ParsedLink
import fr.lillite.partage.core.TransferEngine
import fr.lillite.partage.core.TransferInfo
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * LE-28..LE-34: the web page in a real browser (Chromium driven by Playwright), against the real
 * server and engine: sign-in, no CSP violation nor script error, no accessibility fault found by
 * axe-core (WCAG 2.2 A and AA), a magnet added with its options, the detail, a setting changed and
 * read back, the language, signing out; captures light and dark in three sizes. The tools come from
 * net-bittorrent/interop/webui-browser.sh; without them the test is skipped (never failed). CI only:
 * needs the native engine.
 */
class WebUiBrowserTest {
    /** An eMule engine with one download: the page's « eMule » tab (LE-32) is shown and walked through too. */
    private class FakeEmule : TransferEngine {
        override val network = NetworkId.ED2K
        override val status = MutableStateFlow(EngineStatus(true, "eMule"))
        override val transfers = MutableStateFlow(
            listOf(TransferInfo("e1", NetworkId.ED2K, "essai-emule.iso", TransferState.DOWNLOADING, 1_000_000, 250_000, 10_000, 0, 3, 2, 75)),
        )

        override fun start() = Unit

        override fun stop() = Unit

        override fun accepts(link: ParsedLink) = false

        override suspend fun add(link: ParsedLink): String = error("pas de lien eMule dans ce test")

        override fun pause(id: String) = Unit

        override fun resume(id: String) = Unit

        override fun remove(id: String, deleteFiles: Boolean) = Unit
    }

    @Test fun thePageWorksInARealBrowser() {
        val tools = File(System.getProperty("webui.tests").orEmpty())
        val installed = File(tools, "node_modules/playwright").isDirectory
        // in its CI job the tools must be there: a failed install fails the test instead of skipping it
        check(installed || System.getProperty("webui.require") != "true") { "Playwright absent alors que le job page-web l'installe" }
        assumeTrue("Playwright absent (net-bittorrent/interop/webui-browser.sh)", installed)
        val root = Files.createTempDirectory("webuibrowser").toFile()
        val captures = File(System.getProperty("webui.captures") ?: File(root, "captures").path)
        val engine = TorrentEngine(
            File(root, "data"),
            File(root, "dl"),
            BtSettings(listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false),
        )
        try {
            engine.start()
            // the « Liens » tab exists only with the links' store (LE-34): given, so that the browser walks it too
            val shares = fr.lillite.partage.bittorrent.web.WebShares(File(root, "liens.bin"))
            WebUiServer(engine, 0, "motdepasse", bindAll = false, qbt = QbtSetup(object : QbtHooks {}, File(root, "qbt")), others = listOf(FakeEmule()), shares = shares).use { srv ->
                val p = ProcessBuilder("node", File(tools, "run.js").path, "http://127.0.0.1:${srv.port}", "motdepasse", captures.path)
                    .directory(tools).redirectErrorStream(true).start()
                // read on its own thread: a browser that hangs is stopped after 10 minutes instead of holding the build
                var out = ""
                val reader = Thread { out = p.inputStream.bufferedReader().readText() }.apply { start() }
                if (!p.waitFor(10, TimeUnit.MINUTES)) {
                    p.destroyForcibly()
                    reader.join(10_000)
                    throw AssertionError("la page n'a pas fini en 10 minutes :\n$out")
                }
                reader.join(10_000)
                println(out)
                assertEquals(out, 0, p.exitValue())
                assertEquals(out, "OK", out.trim().lines().last())
                // LE-31: the change made in the browser reached the engine itself
                assertEquals(51413, engine.settings.listenPort)
            }
        } finally {
            engine.close()
        }
    }
}
