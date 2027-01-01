package fr.lillite.partage.core.index

import fr.lillite.partage.core.index.InstanceHarvest.Instance
import fr.lillite.partage.core.index.InstanceHarvest.Kind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

class InstanceHarvestTest {
    private val dir: File = Files.createTempDirectory("inst").toFile()

    /** A fake bitmagnet: its torrents (hash → last change), served newest change first, by offset. */
    private class FakeBitmagnet {
        val torrents = linkedMapOf<String, Long>()
        val asked = mutableListOf<Int>()

        fun call(url: String, body: String?): String {
            require(url.endsWith("/graphql") && body != null)
            val input = Json.parseToJsonElement(body).jsonObject["variables"]!!.jsonObject["input"]!!.jsonObject
            val offset = input["offset"]!!.jsonPrimitive.int
            val limit = input["limit"]!!.jsonPrimitive.int
            asked += offset
            val sorted = torrents.entries.sortedByDescending { it.value }
            val page = sorted.drop(offset).take(limit)
            val items = page.joinToString(",") { (h, at) ->
                val date = Instant.ofEpochMilli(at).toString()
                """{"infoHash":"$h","title":"T $h","contentType":"movie","seeders":3,"leechers":1,"publishedAt":"$date","updatedAt":"$date",""" +
                    """"torrent":{"name":"Torrent ${h.take(6)}","size":1000,"filesCount":2}}"""
            }
            return """{"data":{"torrentContent":{"search":{"hasNextPage":${offset + limit < sorted.size},"items":[$items]}}}}"""
        }
    }

    private fun hash(i: Int) = "%040x".format(i)

    private companion object {
        const val T0 = 1_700_000_000_000L
        const val HOUR = 3_600_000L
    }

    private fun run(h: InstanceHarvest) = h.pages().flatMap { it.torrents }.map { it.hash }.toList()

    @Test fun rs102BitmagnetIsReadWholeThenOnlyWhatIsNew() {
        val fake = FakeBitmagnet()
        (1..250).forEach { fake.torrents[hash(it)] = T0 + it * HOUR }
        val state = InstanceState(File(dir, "b.json"))
        val inst = Instance(Kind.BITMAGNET, "http://192.168.1.20:3333/")
        val first = run(InstanceHarvest(inst, fake::call, state, sleep = {}))
        assertEquals(250, first.toSet().size)
        assertEquals(listOf(0, 100, 200), fake.asked)
        // two new torrents and one changed: only those come next time, in one page, with the last
        // pass's newest (read again: 10 minutes of overlap, the index drops what it already has)
        fake.torrents[hash(300)] = T0 + 300 * HOUR
        fake.torrents[hash(301)] = T0 + 301 * HOUR
        fake.torrents[hash(5)] = T0 + 302 * HOUR
        fake.asked.clear()
        val second = run(InstanceHarvest(inst, fake::call, state, sleep = {}))
        assertEquals(setOf(hash(300), hash(301), hash(5), hash(250)), second.toSet())
        assertEquals(listOf(0), fake.asked)
        // nothing new: one call, only the overlap read again
        fake.asked.clear()
        assertEquals(listOf(hash(5)), run(InstanceHarvest(inst, fake::call, state, sleep = {})))
        assertEquals(1, fake.asked.size)
    }

    @Test fun rs102ACutImportGoesOnAtItsPage() {
        val fake = FakeBitmagnet()
        (1..250).forEach { fake.torrents[hash(it)] = T0 + it * HOUR }
        val state = InstanceState(File(dir, "c.json"))
        val inst = Instance(Kind.BITMAGNET, "https://moi.example")
        val it1 = InstanceHarvest(inst, fake::call, state, sleep = {}).pages().iterator()
        it1.next()
        it1.next()
        // the first page written, the second asked: the place moved on
        assertEquals(100, InstanceState(File(dir, "c.json")).of(inst.key).offset)
        fake.asked.clear()
        val rest = run(InstanceHarvest(inst, fake::call, InstanceState(File(dir, "c.json")), sleep = {}))
        assertEquals(listOf(100, 200), fake.asked)
        assertEquals(150, rest.size)
        assertTrue(runCatching { InstanceHarvest(inst, fake::call, state, sleep = {}).pages { true }.toList() }.exceptionOrNull() is java.util.concurrent.CancellationException)
    }

    @Test fun rs102AGraphQlErrorIsTold() {
        val failure = runCatching {
            InstanceHarvest(Instance(Kind.BITMAGNET, "http://h"), { _, _ -> """{"errors":[{"message":"unknown field"}]}""" }, InstanceState(File(dir, "e.json")), sleep = {}).pages().toList()
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty(), failure?.message.orEmpty().contains("unknown field"))
    }

    @Test fun rs102MagneticowGoesOnAfterTheLastTorrentRead() {
        val all = (1..150).map { i -> """{"id":$i,"infoHash":"${hash(i)}","name":"Fichier $i","size":${i * 10},"discoveredOn":${1_600_000_000 + i},"nFiles":1}""" }
        val urls = mutableListOf<String>()
        fun call(url: String, body: String?): String {
            assertEquals(null, body)
            urls += url
            val after = Regex("lastID=(\\d+)").find(url)?.groupValues?.get(1)?.toInt() ?: 0
            return all.drop(after).take(100).joinToString(",", "[", "]")
        }
        val state = InstanceState(File(dir, "m.json"))
        val inst = Instance(Kind.MAGNETICOW, "http://nas.local:8080")
        val first = InstanceHarvest(inst, ::call, state, sleep = {}).pages().flatMap { it.torrents }.toList()
        assertEquals(150, first.size)
        assertEquals(1_600_000_001_000L, first.first().published)
        assertTrue(urls[1], urls[1].contains("lastOrderedValue=1600000100&lastID=100"))
        urls.clear()
        assertEquals(0, InstanceHarvest(inst, ::call, state, sleep = {}).pages().flatMap { it.torrents }.count())
        assertTrue(urls.single().contains("lastID=150"))
    }

    @Test fun rs102AChangeWrittenLateOrInTheSameInstantIsNeverLost() {
        val fake = FakeBitmagnet()
        (1..10).forEach { fake.torrents[hash(it)] = T0 + it * HOUR }
        val state = InstanceState(File(dir, "late.json"))
        val inst = Instance(Kind.BITMAGNET, "http://192.168.1.20:3333")
        run(InstanceHarvest(inst, fake::call, state, sleep = {}))
        // committed after the pass, dated 5 minutes before its newest, and one in the very same millisecond
        fake.torrents[hash(50)] = T0 + 10 * HOUR - 5 * 60_000
        fake.torrents[hash(51)] = T0 + 10 * HOUR
        assertTrue(run(InstanceHarvest(inst, fake::call, state, sleep = {})).containsAll(listOf(hash(50), hash(51))))
    }

    @Test fun rs102ADateWithTheServersOwnZoneIsRead() {
        val page = """{"data":{"torrentContent":{"search":{"hasNextPage":false,"items":[""" +
            """{"infoHash":"${hash(1)}","title":"Film","contentType":"movie","publishedAt":"2026-12-31T10:00:00.123456+01:00",""" +
            """"updatedAt":"2026-12-31T10:00:00.123456+01:00","torrent":{"name":"Film","size":1,"filesCount":1}}]}}}}"""
        val state = InstanceState(File(dir, "tz.json"))
        val inst = Instance(Kind.BITMAGNET, "http://h")
        val t = InstanceHarvest(inst, { _, _ -> page }, state, sleep = {}).pages().single().torrents.single()
        assertEquals(Instant.parse("2026-12-31T09:00:00.123Z").toEpochMilli(), t.published)
        assertEquals(Instant.parse("2026-12-31T09:00:00.123Z").toEpochMilli(), state.of(inst.key).mark)
    }

    @Test fun rs102TheOrderHasASecondKeySoAnOffsetNeverSkipsNorDoubles() {
        val order = Json.parseToJsonElement(InstanceHarvest.bitmagnetQuery(0)).jsonObject["variables"]!!.jsonObject["input"]!!.jsonObject["orderBy"].toString()
        assertTrue(order, order.contains("updated_at") && order.contains("info_hash"))
    }

    @Test fun rs102AnInstanceIgnoringThePagesIsToldInsteadOfReadForEver() {
        val same = FakeBitmagnet().apply { (1..200).forEach { torrents[hash(it)] = T0 + it * HOUR } }
        val stuck = { url: String, body: String? ->
            same.call(url, body!!.replace(Regex(""""offset":\d+"""), "\"offset\":0"))
        }
        val b = runCatching { InstanceHarvest(Instance(Kind.BITMAGNET, "http://h"), stuck, InstanceState(File(dir, "s1.json")), sleep = {}).pages().toList() }
        assertTrue(b.exceptionOrNull()?.message.orEmpty().contains("pagination"))
        val page = (1..100).joinToString(",", "[", "]") { """{"id":$it,"infoHash":"${hash(it)}","name":"F $it","size":1,"discoveredOn":1,"nFiles":1}""" }
        val m = runCatching { InstanceHarvest(Instance(Kind.MAGNETICOW, "http://h"), { _, _ -> page }, InstanceState(File(dir, "s2.json")), sleep = {}).pages().toList() }
        assertTrue(m.exceptionOrNull()?.message.orEmpty().contains("pagination"))
    }

    @Test fun rs102TheListRemovedForgetsEveryImportIntoItAndKindsNeverMix() {
        val state = InstanceState(File(dir, "f.json"))
        val b = Instance(Kind.BITMAGNET, "http://192.168.1.2:3333")
        val m = Instance(Kind.MAGNETICOW, "http://192.168.1.2:3333")
        assertTrue(b.key != m.key)
        state.put(b.key, InstanceState.Mark(mark = 5, origin = b.origin))
        state.put("BITMAGNET:https://192.168.1.2", InstanceState.Mark(mark = 6, origin = b.origin))
        state.put(m.key, InstanceState.Mark(lastValue = "1", lastId = 3, origin = m.origin))
        state.forgetOrigin(b.origin)
        val again = InstanceState(File(dir, "f.json"))
        assertEquals(null, again.of(b.key).mark)
        assertEquals(null, again.of("BITMAGNET:https://192.168.1.2").mark)
        assertEquals(3L, again.of(m.key).lastId)
    }

    @Test fun rs102OnlyALiteralAddressAtHomeIsReachedDirectlyAndNeverLookedUp() {
        listOf("http://192.168.1.20:3333", "http://10.0.0.2", "http://127.0.0.1:8080", "http://nas.local:3333", "http://[fd00::1]:3333").forEach {
            assertTrue(it, HomeNetwork.onLocalNetwork(it))
        }
        listOf("http://exemple.org", "https://8.8.8.8", "http://192.168.1.example.org", "http://999.1.1.1").forEach { assertFalse(it, HomeNetwork.onLocalNetwork(it)) }
        assertFalse(HomeNetwork.passwordSafe("http://exemple.org", "secret"))
        assertTrue(HomeNetwork.passwordSafe("http://exemple.org", ""))
    }

    @Test fun rs102OnlyAPlainAddressIsTaken() {
        assertTrue(Instance(Kind.BITMAGNET, "http://192.168.1.2:3333").valid())
        assertFalse(Instance(Kind.BITMAGNET, "ftp://h").valid())
        assertFalse("pas de mot de passe dans l'adresse", Instance(Kind.BITMAGNET, "http://u:p@h").valid())
        assertEquals("bitmagnet (192.168.1.2)", Instance(Kind.BITMAGNET, "http://192.168.1.2:3333/").origin)
    }
}
