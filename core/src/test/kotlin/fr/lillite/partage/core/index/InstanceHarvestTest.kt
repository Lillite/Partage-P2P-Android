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

    private fun run(h: InstanceHarvest) = h.pages().flatMap { it.torrents }.map { it.hash }.toList()

    @Test fun rs102BitmagnetIsReadWholeThenOnlyWhatIsNew() {
        val fake = FakeBitmagnet()
        (1..250).forEach { fake.torrents[hash(it)] = 1_000_000L + it * 1000 }
        val state = InstanceState(File(dir, "b.json"))
        val inst = Instance(Kind.BITMAGNET, "http://192.168.1.20:3333/")
        val first = run(InstanceHarvest(inst, fake::call, state, sleep = {}))
        assertEquals(250, first.toSet().size)
        assertEquals(listOf(0, 100, 200), fake.asked)
        // two new torrents and one changed: only those come next time, in one page
        fake.torrents[hash(300)] = 9_000_000L
        fake.torrents[hash(301)] = 9_001_000L
        fake.torrents[hash(5)] = 9_002_000L
        fake.asked.clear()
        val second = run(InstanceHarvest(inst, fake::call, state, sleep = {}))
        assertEquals(setOf(hash(300), hash(301), hash(5)), second.toSet())
        assertEquals(listOf(0), fake.asked)
        // nothing new: one call, nothing read
        fake.asked.clear()
        assertEquals(emptyList<String>(), run(InstanceHarvest(inst, fake::call, state, sleep = {})))
        assertEquals(1, fake.asked.size)
    }

    @Test fun rs102ACutImportGoesOnAtItsPage() {
        val fake = FakeBitmagnet()
        (1..250).forEach { fake.torrents[hash(it)] = 1_000_000L + it * 1000 }
        val state = InstanceState(File(dir, "c.json"))
        val inst = Instance(Kind.BITMAGNET, "https://moi.example")
        val it1 = InstanceHarvest(inst, fake::call, state, sleep = {}).pages().iterator()
        it1.next()
        it1.next()
        // the first page written, the second asked: the place moved on
        assertEquals(100, InstanceState(File(dir, "c.json")).of(inst.base).offset)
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

    @Test fun rs102OnlyAPlainAddressIsTaken() {
        assertTrue(Instance(Kind.BITMAGNET, "http://192.168.1.2:3333").valid())
        assertFalse(Instance(Kind.BITMAGNET, "ftp://h").valid())
        assertFalse("pas de mot de passe dans l'adresse", Instance(Kind.BITMAGNET, "http://u:p@h").valid())
        assertEquals("bitmagnet (192.168.1.2)", Instance(Kind.BITMAGNET, "http://192.168.1.2:3333/").origin)
    }
}
