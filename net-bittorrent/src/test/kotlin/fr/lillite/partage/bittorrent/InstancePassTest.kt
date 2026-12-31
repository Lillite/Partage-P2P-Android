package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.InstanceHarvest
import fr.lillite.partage.core.index.InstanceState
import fr.lillite.partage.core.index.SqliteTorrentStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files

/** RS-102: a pass of the user's own instance into a real index, with a fake magneticow. */
class InstancePassTest {
    private val dir: File = Files.createTempDirectory("instp").toFile()
    private val index = DhtIndex(File(dir, "i.jsonl"), disk = SqliteTorrentStore.open(File(dir, "i.db")))
    private val state = InstanceState(File(dir, "s.json"))
    private val history = ImportHistory(File(dir, "h.jsonl"))
    private val inst = InstanceHarvest.Instance(InstanceHarvest.Kind.MAGNETICOW, "http://192.168.1.20:8080")
    private var calls = 0

    /** 250 torrents, 100 a page, after the last id read. */
    private fun magneticow(url: String, body: String?): String {
        calls++
        val after = Regex("lastID=(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: 0
        return (after + 1..minOf(after + 100, 250)).joinToString(",", "[", "]") {
            """{"id":$it,"infoHash":"${"%040x".format(it)}","name":"Fichier numero $it","size":$it,"discoveredOn":${1_600_000_000 + it},"nFiles":1}"""
        }
    }

    private fun pass(metered: () -> Boolean = { false }) =
        InstanceFetch.pass(index, history, state, inst, ::magneticow, ImportPause.NEVER, {}, null, metered, sleep = {})

    @Test fun rs102APassEntersItsTorrentsUnderTheInstancesOwnListAndTellsIt() {
        assertEquals(250, pass())
        assertEquals(listOf("magneticow (192.168.1.20)"), index.origins().map { it.name })
        assertEquals(250, history.read().single().added)
        // the next pass: nothing new, nothing told
        assertEquals(0, pass())
        assertEquals(1, history.read().size)
    }

    @Test fun rs102TheWifiIsAskedBeforeEveryCallAndALostWifiKeepsThePageRead() {
        assertTrue(runCatching { pass { true } }.exceptionOrNull()?.message == INSTANCE_WIFI)
        assertEquals("rien demandé en données mobiles", 0, calls)
        // the Wi-Fi lost after the first page: that page stays, the next pass goes on after it
        val failure = runCatching { pass { calls >= 1 } }.exceptionOrNull()
        assertEquals(INSTANCE_WIFI, failure?.message)
        assertEquals(100, index.size)
        calls = 0
        assertEquals(150, pass())
    }

    @Test fun rs102AtHomeDirectlyElsewhereThroughTheProxyNeverAroundItAndNoPasswordInClear() {
        val side = Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("proxy", 1080))
        assertSame(Proxy.NO_PROXY, InstanceFetch.route(inst, "secret") { side })
        val away = InstanceHarvest.Instance(InstanceHarvest.Kind.BITMAGNET, "https://moi.example")
        assertSame(side, InstanceFetch.route(away, "secret") { side })
        assertTrue("proxy à identifiant : refusé, jamais contourné", runCatching { InstanceFetch.route(away, "") { null } }.isFailure)
        val clear = InstanceHarvest.Instance(InstanceHarvest.Kind.MAGNETICOW, "http://moi.example")
        assertTrue(runCatching { InstanceFetch.route(clear, "secret") { side } }.exceptionOrNull()?.message.orEmpty().contains("https"))
        assertSame(side, InstanceFetch.route(clear, "") { side })
    }
}
