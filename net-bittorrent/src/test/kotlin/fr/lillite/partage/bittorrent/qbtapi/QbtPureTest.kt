package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.BtTorrent
import fr.lillite.partage.bittorrent.Encryption
import fr.lillite.partage.core.TransferState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of the qBittorrent API that need no engine (LE-15, LE-17, LE-18). */
class QbtPureTest {
    private fun row(
        state: TransferState,
        progress: Float = 0.5f,
        down: Long = 0,
        up: Long = 0,
        id: String = "a".repeat(64),
        v1: String? = "b".repeat(40),
    ) = BtTorrent(
        id = id, name = "t", state = state, progress = progress, totalWanted = 100, wantedDone = 50, totalSize = 100,
        downRate = down, upRate = up, peers = 0, seeds = 0, totalPeersInSwarm = 0, totalSeedsInSwarm = 0,
        uploadedTotal = 0, downloadedTotal = 0, etaSeconds = null, queuePosition = 0, savePath = "/x",
        sequential = false, autoManaged = true, isPrivate = false, trackerHosts = emptyList(), category = "",
        tags = emptySet(), addedAt = 0, completedAt = 0, activeSeconds = 0, seedingSeconds = 0, error = null, v1Hash = v1,
    )

    /** LE-18: qBittorrent 5 state names, the hash qBittorrent clients know (v1, else v2 cut to 40). */
    @Test fun le18StatesAndHashes() {
        assertEquals("stoppedDL", QbtJson.state(row(TransferState.PAUSED)))
        assertEquals("stoppedUP", QbtJson.state(row(TransferState.PAUSED, progress = 1f)))
        assertEquals("stoppedUP", QbtJson.state(row(TransferState.FINISHED)))
        assertEquals("queuedDL", QbtJson.state(row(TransferState.QUEUED)))
        assertEquals("checkingUP", QbtJson.state(row(TransferState.CHECKING, progress = 1f)))
        assertEquals("metaDL", QbtJson.state(row(TransferState.METADATA)))
        assertEquals("forcedMetaDL", QbtJson.state(row(TransferState.METADATA), forced = true))
        assertEquals("uploading", QbtJson.state(row(TransferState.SEEDING, up = 5)))
        assertEquals("stalledUP", QbtJson.state(row(TransferState.SEEDING)))
        assertEquals("forcedUP", QbtJson.state(row(TransferState.SEEDING), forced = true))
        assertEquals("downloading", QbtJson.state(row(TransferState.DOWNLOADING)))
        assertEquals("stalledDL", QbtJson.state(row(TransferState.STALLED)))
        assertEquals("error", QbtJson.state(row(TransferState.ERROR)))
        assertEquals("b".repeat(40), row(TransferState.PAUSED).qbtHash)
        assertEquals("a".repeat(40), row(TransferState.PAUSED, v1 = null).qbtHash)
    }

    /** LE-18: every filter of torrents/info, with the 4.x names. */
    @Test fun le18Filters() {
        val dl = row(TransferState.DOWNLOADING, down = 10)
        val idleDl = row(TransferState.STALLED)
        val seed = row(TransferState.SEEDING, progress = 1f)
        val stopped = row(TransferState.PAUSED)
        assertTrue(QbtTorrentsRead.matches("downloading", dl))
        assertFalse(QbtTorrentsRead.matches("downloading", stopped))
        assertTrue(QbtTorrentsRead.matches("seeding", seed))
        assertTrue(QbtTorrentsRead.matches("completed", seed))
        assertTrue(QbtTorrentsRead.matches("stopped", stopped))
        assertTrue(QbtTorrentsRead.matches("paused", stopped))
        assertTrue(QbtTorrentsRead.matches("running", dl))
        assertTrue(QbtTorrentsRead.matches("resumed", dl))
        assertTrue(QbtTorrentsRead.matches("active", dl))
        assertTrue(QbtTorrentsRead.matches("inactive", idleDl))
        assertTrue(QbtTorrentsRead.matches("stalled_downloading", idleDl))
        assertTrue(QbtTorrentsRead.matches("stalled_uploading", seed))
        assertFalse(QbtTorrentsRead.matches("stalled", stopped))
        assertTrue(QbtTorrentsRead.matches("errored", row(TransferState.ERROR)))
        assertTrue(QbtTorrentsRead.matches("checking", row(TransferState.CHECKING)))
        assertFalse(QbtTorrentsRead.matches("moving", dl))
        assertTrue(QbtTorrentsRead.matches("all", stopped))
        // an unknown filter hides nothing, like qBittorrent
        assertTrue(QbtTorrentsRead.matches("nimportequoi", stopped))
    }

    private fun state(torrents: Map<String, JsonObject>, tags: Set<String> = emptySet(), cats: Map<String, JsonObject> = emptyMap(), dl: Int = 0) =
        QbtState(torrents, cats, tags, buildJsonObject { put("dl_info_speed", dl) })

    private fun t(progress: Double, name: String = "x") = buildJsonObject {
        put("name", name)
        put("progress", progress)
    }

    /** LE-17: full update first, then only changed fields, removals, and a full update for an unknown rid. */
    @Test fun le17SyncDiffs() {
        val sync = QbtSyncState(keep = 2)
        val first = sync.answer(0, state(mapOf("h1" to t(0.1), "h2" to t(0.2)), tags = setOf("a")))
        assertEquals(true, first["full_update"]?.jsonPrimitive?.content?.toBoolean())
        val rid = first["rid"]!!.jsonPrimitive.int
        val second = sync.answer(rid, state(mapOf("h1" to t(0.5)), tags = setOf("b"), dl = 7))
        assertNull(second["full_update"])
        assertEquals(JsonObject(mapOf("progress" to JsonPrimitive(0.5))), second["torrents"]!!.jsonObject["h1"])
        assertEquals(JsonArray(listOf(JsonPrimitive("h2"))), second["torrents_removed"])
        assertEquals(JsonArray(listOf(JsonPrimitive("b"))), second["tags"])
        assertEquals(JsonArray(listOf(JsonPrimitive("a"))), second["tags_removed"])
        assertEquals(7, second["server_state"]!!.jsonObject["dl_info_speed"]!!.jsonPrimitive.int)
        // nothing changed: no torrents key at all
        val third = sync.answer(second["rid"]!!.jsonPrimitive.int, state(mapOf("h1" to t(0.5)), tags = setOf("b"), dl = 7))
        assertNull(third["torrents"])
        assertNull(third["server_state"])
        // rid 1 fell out of the 2 kept states: a full update again
        assertEquals("true", sync.answer(rid, state(emptyMap()))["full_update"]?.jsonPrimitive?.content)
    }

    /** LE-15: preferences read and written to the app's own settings; unknown keys named for the log. */
    @Test fun le15PreferencesRoundTrip() {
        val s = BtSettings(listenPort = 6881, dht = true, encryption = Encryption.PREFERRED, downloadLimit = 0)
        val read = QbtPrefs.read(s, emptyMap())
        assertEquals(6881, read["listen_port"]!!.jsonPrimitive.int)
        assertEquals("true", read["dht"]!!.jsonPrimitive.content)
        assertEquals(0, read["encryption"]!!.jsonPrimitive.int)
        val changed = QbtPrefs.apply(
            s,
            buildJsonObject {
                put("listen_port", 51413)
                put("dht", false)
                put("encryption", 1)
                put("dl_limit", 2048)
                put("listen_port_typo", 1)
            },
        )
        assertEquals(51413, changed.listenPort)
        assertFalse(changed.dht)
        assertEquals(Encryption.REQUIRED, changed.encryption)
        assertEquals(2048, changed.downloadLimit)
        assertEquals(setOf("listen_port_typo", "web_ui_port"), QbtPrefs.ignored(setOf("listen_port", "listen_port_typo", "web_ui_port", "save_path")))
        // a wrong type changes nothing
        assertEquals(s.listenPort, QbtPrefs.apply(s, buildJsonObject { put("listen_port", "abc") }).listenPort)
        assertTrue(read.keys.size > 50)
    }
}
