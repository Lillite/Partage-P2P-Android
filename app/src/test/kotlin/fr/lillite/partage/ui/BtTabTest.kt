package fr.lillite.partage.ui

import fr.lillite.partage.BtTabSettings
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.NetBadge
import fr.lillite.partage.core.MergedHit
import fr.lillite.partage.core.NetworkId
import fr.lillite.partage.core.SearchHit
import fr.lillite.partage.core.TransferState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Lot 1a of the BitTorrent tab: what the list rows, the tools and the search badge decide. */
class BtTabTest {
    // lot L3: the lines are read from the strings files; the test checks the French ones
    @Before fun french() = fr.lillite.partage.i18n.SourceTexts.useFrench()

    @After fun done() {
        fr.lillite.partage.i18n.AppText.forTests = null
    }

    private fun t(
        id: String = "a", state: TransferState = TransferState.DOWNLOADING, progress: Float = 0.5f, error: String? = null,
        trackers: List<String> = emptyList(), private: Boolean = false, category: String = "", queue: Int = 2,
    ) = BtTorrent(
        id, "Nom $id", state, progress, 2048, 1024, 2048, 1024, 512, 7, 3, 40, 20, 100, 200, 90, queue, "/stockage/Download",
        false, true, private, trackers, category, setOf("série"), 0, 0, 0, 0, error,
    )

    @Test
    fun la16ToneFollowsTheState() {
        assertEquals(BtTone.ACTIVE, btTone(t()))
        assertEquals(BtTone.SEEDING, btTone(t(state = TransferState.SEEDING, progress = 1f)))
        assertEquals(BtTone.PAUSED, btTone(t(state = TransferState.PAUSED)))
        assertEquals(BtTone.WAITING, btTone(t(state = TransferState.STALLED)))
        assertEquals(BtTone.WAITING, btTone(t(state = TransferState.QUEUED)))
        assertEquals(BtTone.CHECKING, btTone(t(state = TransferState.METADATA)))
        assertEquals(BtTone.DONE, btTone(t(state = TransferState.FINISHED, progress = 1f)))
        // an error wins over any state
        assertEquals(BtTone.ERROR, btTone(t(state = TransferState.SEEDING, error = "disque plein")))
    }

    @Test
    fun la14RowsShowOnlyWhatIsChosen() {
        val all = BtTabSettings()
        assertTrue(btUsesClassicRow(all)) // default: the historical row, unchanged
        assertEquals("téléchargement · 50 % · 1,0 Ko / 2,0 Ko · file n° 3", btStatusLine(t(), all))
        assertEquals("↓ 1,0 Ko/s · ↑ 512 o/s · 7 pairs (3 complets) · ratio 0,50 · reste 1 min 30 s", btActivityLine(t(), all).replace('.', ','))
        val few = all.copy(showSize = false, showQueue = false, showRates = false, showRatio = false, showEta = false)
        assertFalse(btUsesClassicRow(few))
        assertEquals("téléchargement · 50 %", btStatusLine(t(), few))
        assertEquals("7 pairs (3 complets)", btActivityLine(t(), few))
        assertEquals("", btActivityLine(t(), few.copy(showPeers = false)))
        assertFalse(btUsesClassicRow(all.copy(density = "COMPACT")))
        assertEquals(BtDensity.COMFORTABLE, BtDensity.of("n'importe quoi"))
        assertEquals(BtDensity.DETAILED, BtDensity.of("DETAILED"))
        assertEquals(listOf("Films", "série", "privé"), btLabels(t(private = true, category = "Films")))
    }

    @Test
    fun la17BadgeOfATorrentAndOfAResult() {
        assertEquals(NetBadge.PUBLIC, btBadge(t(trackers = listOf("t.example")), i2pOn = true))
        assertEquals(NetBadge.I2P, btBadge(t(trackers = listOf("tracker2.postman.i2p")), i2pOn = true))
        assertEquals(NetBadge.MIXED, btBadge(t(trackers = listOf("tracker2.postman.i2p", "t.example")), i2pOn = true))
        assertEquals(NetBadge.PUBLIC, btBadge(t(trackers = listOf("tracker2.postman.i2p")), i2pOn = false))
        // a private torrent only uses its trackers: no DHT that could make it mixed
        assertEquals(NetBadge.PUBLIC, btBadge(t(trackers = listOf("t.example"), private = true), i2pOn = true))
        fun hit(vararg links: String) = MergedHit("k", "x", 1, links.map { SearchHit("x", 1, it, NetworkId.BITTORRENT, "o") }, setOf(NetworkId.BITTORRENT), emptySet(), 1, 0, 0.0)
        assertNull(btResultBadge(hit("magnet:?xt=urn:btih:aa&tr=udp%3A%2F%2Ft.example%3A80")))
        assertEquals(NetBadge.I2P, btResultBadge(hit("magnet:?xt=urn:btih:aa&tr=http%3A%2F%2Fa.i2p%2Fa")))
        assertEquals(NetBadge.MIXED, btResultBadge(hit("magnet:?xt=urn:btih:aa&tr=http%3A%2F%2Fa.i2p%2Fa", "magnet:?xt=urn:btih:aa&tr=udp%3A%2F%2Ft.example%3A80")))
        assertNull(btResultBadge(hit("https://site.example/x.torrent")))
    }

    @Test
    fun la19OnlyFinishedTorrentsLeaveTheList() {
        val list = listOf(
            t("dl"), t("seed", TransferState.SEEDING, 1f), t("done", TransferState.FINISHED, 1f),
            t("err", TransferState.SEEDING, 1f, error = "x"), t("pausedFull", TransferState.PAUSED, 1f), t("pausedHalf", TransferState.PAUSED, 0.5f),
        )
        assertEquals(listOf("seed", "done", "pausedFull"), btFinished(list))
    }

    @Test
    fun la13EveryToolOpensAnExistingSettingsPage() {
        val settings = listOf(File("src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt"), File("app/src/main/kotlin/fr/lillite/partage/ui/SettingsScreen.kt")).first { it.isFile }.readText()
        // A page is routed either by its name ("trackers" ->) or by its SettingsPages constant (SettingsPages.PUBLIC_TRACKERS ->).
        val constants = Regex("""const val (\w+) = "([^"]+)["]""").findAll(settings).associate { it.groupValues[2] to it.groupValues[1] }
        BT_TOOLS.forEach { tool ->
            val routed = settings.contains("\"${tool.page}\" ->") || constants[tool.page]?.let { settings.contains("SettingsPages.$it ->") } == true
            assertTrue("page ${tool.page}", routed)
        }
        assertEquals(BT_TOOLS.size, BT_TOOLS.map { it.page }.distinct().size)
    }
}
