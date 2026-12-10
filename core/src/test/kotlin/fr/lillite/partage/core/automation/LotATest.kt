package fr.lillite.partage.core.automation

import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.BackupRotation
import fr.lillite.partage.core.backup.Handover
import fr.lillite.partage.core.stats.TrafficHistory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SettingsDiffTest {
    private val defaults = Json.parseToJsonElement("""{"a":1,"b":{"c":true,"d":"x","webUiPassword":""},"l":[1,2],"lastListUpdate":0}""")
    private val current = Json.parseToJsonElement("""{"a":2,"b":{"c":true,"d":"y","webUiPassword":"secret123"},"l":[1,2,3],"lastListUpdate":99}""")

    @Test fun changedSettingsWithoutState() {
        val d = SettingsDiff.diff(defaults, current, ignored = setOf("lastListUpdate"))
        assertEquals(listOf("a", "b.d", "b.webUiPassword", "l"), d.map { it.path })
        assertEquals("••••", SettingsDiff.show("b.webUiPassword", d[2].after))
        assertEquals("oui", SettingsDiff.show("b.c", JsonPrimitive(true)))
    }

    @Test fun backToDefaultOneByOne() {
        val back = SettingsDiff.set(current as JsonObject, "b.d", JsonPrimitive("x"))
        assertEquals(listOf("a", "b.webUiPassword", "l", "lastListUpdate"), SettingsDiff.diff(defaults, back).map { it.path })
        val over = SettingsDiff.overlay(current, Json.parseToJsonElement("""{"b":{"c":false}}""") as JsonObject)
        assertEquals("false", ((over["b"] as JsonObject)["c"] as JsonPrimitive).content)
        assertEquals("y", ((over["b"] as JsonObject)["d"] as JsonPrimitive).content)
    }

    @Test fun historyKeepsNoSecretAndSurvivesTheFile() {
        val h = SettingsHistory(max = 3)
        val ev = h.record(defaults, current, at = 1_000, ignored = setOf("lastListUpdate"))
        assertEquals(4, ev.size)
        val pw = ev.first { it.path == "b.webUiPassword" }
        assertTrue(pw.secret); assertNull(pw.after)
        assertEquals(3, h.all().size)
        val back = SettingsHistory().apply { load(h.lines()) }
        assertEquals(h.all(), back.all())
        val odd = SettingEvent(5, "x", "a\tb\nc\\", null)
        assertEquals(odd, SettingEvent.parse(odd.line()))
    }
}

class BackupTest {
    @Test fun encryptedArchiveRoundTrip() {
        val parts = mapOf("reglages.json" to "{\"a\":1}".toByteArray(), "amis.txt" to ByteArray(5000) { it.toByte() })
        val file = BackupArchive.encrypt(BackupArchive.zip(parts), "mot de passe".toCharArray(), rounds = 20_000)
        assertTrue(BackupArchive.isBackup(file))
        val back = BackupArchive.unzip(BackupArchive.decrypt(file, "mot de passe".toCharArray()))
        assertEquals(parts.keys, back.keys)
        assertArrayEquals(parts["amis.txt"], back["amis.txt"])
        assertFalse("rien en clair", String(file, Charsets.ISO_8859_1).contains("reglages.json"))
        try { BackupArchive.decrypt(file, "faux".toCharArray()); error("accepté") } catch (_: BackupArchive.WrongPassword) {}
        file[file.size - 1] = (file[file.size - 1] + 1).toByte()
        try { BackupArchive.decrypt(file, "mot de passe".toCharArray()); error("accepté") } catch (_: BackupArchive.WrongPassword) {}
        try { BackupArchive.decrypt("pas une sauvegarde du tout, assez longue pour passer".toByteArray(), "x".toCharArray()); error("accepté") } catch (_: BackupArchive.NotABackup) {}
    }

    @Test fun pathsInsideAreNeverPaths() {
        val bo = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(bo).use { z -> z.putNextEntry(java.util.zip.ZipEntry("../../evil")); z.write(1); z.closeEntry(); z.putNextEntry(java.util.zip.ZipEntry("ok")); z.write(2); z.closeEntry() }
        assertEquals(setOf("ok"), BackupArchive.unzip(bo.toByteArray()).keys)
    }

    @Test fun rotationKeepsTheNewestOfOursOnly() {
        val names = listOf("partage-p2p-20261201-030000.ppsav", "partage-p2p-20261203-030000.ppsav", "partage-p2p-20261202-030000.ppsav", "photo.jpg", "partage-p2p-x.ppsav")
        assertEquals(listOf("partage-p2p-20261201-030000.ppsav"), BackupRotation.toDelete(names, 2))
        assertEquals("partage-p2p-20261210-213005.ppsav", BackupRotation.name(java.time.LocalDateTime.of(2026, 12, 10, 21, 30, 5)))
        assertTrue(BackupRotation.due(0, 1, 5))
        assertFalse(BackupRotation.due(1_000, 1, 1_000 + 3_600_000))
        assertTrue(BackupRotation.due(1_000, 7, 1_000 + 7 * 86_400_000L))
        assertFalse(BackupRotation.due(1_000, 0, Long.MAX_VALUE))
    }
}

class AutomationTest {
    @Test fun networkProfiles() {
        val rules = listOf(NetworkRule("wifi:Maison", "maison"), NetworkRule("wifi-public", "public", requireVpn = true), NetworkRule("mobile", "mobile"))
        assertEquals("maison", NetworkProfiles.choose(rules, NetContext(NetContext.Kind.WIFI, "\"Maison\"")).profile)
        val cafe = NetworkProfiles.choose(rules, NetContext(NetContext.Kind.WIFI, "Café"))
        assertEquals("public", cafe.profile); assertTrue(cafe.holdForVpn)
        assertFalse(NetworkProfiles.choose(rules, NetContext(NetContext.Kind.WIFI, "Café", vpn = true)).holdForVpn)
        assertEquals("mobile", NetworkProfiles.choose(rules, NetContext(NetContext.Kind.MOBILE)).profile)
        assertNull(NetworkProfiles.choose(rules, NetContext(NetContext.Kind.NONE)).rule)
    }

    @Test fun rulesFireOnTheirEventOnly() {
        val r = listOf(
            AutoRule("1", trigger = "CHARGER_ON", action = "SPEED_MAX"),
            AutoRule("2", trigger = "BATTERY_BELOW", value = 20, action = "PROFILE", target = "eco"),
            AutoRule("3", trigger = "DOWNLOAD_DONE", filter = "mkv", action = "MOVE_AND_SHARE"),
            AutoRule("4", trigger = "TIME", value = 23 * 60, action = "PAUSE_ALL", enabled = false),
        )
        assertEquals(listOf("1"), AutoRules.fire(r, AutoEvent.Charger(true)).map { it.id })
        assertEquals(listOf("2"), AutoRules.fire(r, AutoEvent.Battery(19, 20)).map { it.id })
        assertTrue("seuil déjà franchi", AutoRules.fire(r, AutoEvent.Battery(18, 19)).isEmpty())
        assertEquals(listOf("3"), AutoRules.fire(r, AutoEvent.DownloadDone("Film.MKV", "/x")).map { it.id })
        assertTrue(AutoRules.fire(r, AutoEvent.DownloadDone("a.iso", "/x")).isEmpty())
        assertTrue("règle coupée", AutoRules.fire(r, AutoEvent.Minute(23 * 60)).isEmpty())
        assertEquals("Si la batterie passe sous 20 %, alors appliquer le profil « Économe ».", AutoRules.describe(r[1]) { "Économe" })
    }

    @Test fun stopWhenDone() {
        val done = StopWhenDone.Item(true, false, 1.2)
        val running = StopWhenDone.Item(false, false, null)
        val paused = StopWhenDone.Item(false, true, null)
        assertFalse(StopWhenDone.shouldStop(0, listOf(done), 1.0))
        assertTrue(StopWhenDone.shouldStop(1, listOf(done, paused), 1.0))
        assertFalse(StopWhenDone.shouldStop(1, listOf(done, running), 1.0))
        assertFalse("rien d'actif", StopWhenDone.shouldStop(1, listOf(paused), 1.0))
        assertTrue(StopWhenDone.shouldStop(2, listOf(done), 1.0))
        assertFalse(StopWhenDone.shouldStop(2, listOf(done), 2.0))
    }
}

class TrafficHistoryTest {
    @Test fun daysWeeksMonthsAndSummary() {
        val h = TrafficHistory()
        val d1 = LocalDate.of(2026, 12, 1); val d2 = LocalDate.of(2026, 12, 10)
        h.sample(TrafficHistory.Net.BITTORRENT, 1_000, 0, TrafficHistory.Link.WIFI, d1) // baseline
        h.sample(TrafficHistory.Net.BITTORRENT, 11_000, 25_000, TrafficHistory.Link.WIFI, d1)
        h.sample(TrafficHistory.Net.ED2K, 0, 0, TrafficHistory.Link.MOBILE, d2)
        h.sample(TrafficHistory.Net.ED2K, 30_000, 0, TrafficHistory.Link.MOBILE, d2)
        h.sample(TrafficHistory.Net.ED2K, 10, 0, TrafficHistory.Link.MOBILE, d2) // engine reset: no negative
        h.sample(TrafficHistory.Net.ED2K, 20, 5, TrafficHistory.Link.MOBILE, d2)
        assertEquals(TrafficHistory.Total(40_010, 25_005), h.total(d1, d2))
        assertEquals(TrafficHistory.Total(10_000, 25_000), h.total(d1, d2, link = TrafficHistory.Link.WIFI))
        val bars = h.bars(TrafficHistory.Period.WEEK, d2, 2)
        assertEquals(listOf(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 7)), bars.map { it.from })
        assertEquals(30_010, bars[1].mobile.down)
        assertEquals("Ce mois-ci : 40010 reçus, 25005 envoyés, ratio 0,6", h.monthSummary(d2) { it.toString() })
        val back = TrafficHistory().apply { load(h.lines()) }
        assertEquals(h.all(), back.all())
    }
}

class HandoverTest {
    @Test fun linkOnlyForLocalAddresses() {
        val o = Handover.Offer("192.168.1.20", 4000, "jeton", ByteArray(32) { 7 }, "move")
        val p = Handover.Offer.parse(o.link())
        assertNotNull(p); assertEquals(4000, p!!.port); assertArrayEquals(o.key, p.key)
        assertNull(Handover.Offer.parse(o.copy(host = "8.8.8.8").link()))
    }

    @Test fun transfersEncryptedAndRefusesAWrongToken() {
        val data = mapOf("sauvegarde" to ByteArray(3_000_000) { (it % 251).toByte() }, "transferts/a.part" to "abc".toByteArray())
        val got = HashMap<String, ByteArray>()
        val server = Handover.Server({ data.map { Handover.Item(it.key, it.value.size.toLong()) } }, { data[it]?.inputStream() }, { n, b -> got[n] = b },
            bind = java.net.InetAddress.getLoopbackAddress())
        server.use {
            val offer = server.offer("127.0.0.1", "sync")
            val c = Handover.Client(offer)
            val list = c.list()
            assertEquals(data.keys, list.map { it.name }.toSet())
            list.forEachIndexed { i, item ->
                val bo = java.io.ByteArrayOutputStream(); c.fetch(item, i, bo)
                assertArrayEquals(data[item.name], bo.toByteArray())
            }
            c.send("amis", "fusion".toByteArray())
            assertEquals("fusion", String(got["amis"]!!))
            // A wrong key cannot read; a wrong token closes the offer for good.
            try { Handover.Client(offer.copy(key = ByteArray(32))).list(); error("lu sans la clé") } catch (_: Exception) {}
            try { Handover.Client(offer.copy(token = "faux")).list(); error("accepté") } catch (_: Exception) {}
            Thread.sleep(200)
            assertTrue(server.closed)
        }
    }
}
