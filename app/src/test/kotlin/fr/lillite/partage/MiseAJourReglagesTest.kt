package fr.lillite.partage

import fr.lillite.partage.bittorrent.MetaStore
import fr.lillite.partage.core.files.deleteTree
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Settings and torrent notes written by the real code of build 175 (the first release with the fixed
 * signature), every switch and number changed from its default, read by today's app: none is lost on the way.
 */
class MiseAJourReglagesTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private fun resource(name: String) = javaClass.getResource("/anciennes-versions/build-175/$name")!!.readText()

    private fun flat(e: JsonElement, path: String = "", out: MutableMap<String, String> = LinkedHashMap()): Map<String, String> {
        if (e is JsonObject) e.forEach { (k, v) -> flat(v, if (path.isEmpty()) k else "$path.$k", out) } else out[path] = e.toString()
        return out
    }

    @Test fun everySettingOfBuild175IsReadBack() {
        val raw = resource("reglages.json")
        val before = flat(json.parseToJsonElement(raw))
        assertTrue(before.size > 200)
        val after = flat(json.encodeToJsonElement(UserSettings.serializer(), json.decodeFromString(UserSettings.serializer(), raw)))
        assertEquals(emptyMap<String, String>(), before.filter { (k, v) -> after[k] != v })
    }

    @Test fun theChoicesOfTheUserGoThroughTheMigration() {
        val now = migrate(json.decodeFromString(UserSettings.serializer(), resource("reglages.json")))
        assertTrue(now.wifiOnly && now.chargingOnly && now.webUi)
        assertEquals("dark", now.theme)
        assertEquals(16, now.lowBatteryPercent)
        assertEquals("cle-de-test", now.indexers.single().apiKey)
        assertEquals(setOf("Source"), now.disabledSources)
        assertEquals("essai", now.emule.nickname)
        assertTrue("tous les réglages restent visibles", now.allSettings)
    }

    @Test fun categoriesAndTagsOfTheTorrentsAreReadBack() {
        val f = File(Files.createTempDirectory("maj").toFile(), "meta.json").apply { writeText(resource("meta.json")) }
        val m = MetaStore(f)["a".repeat(40)]
        assertEquals("Films", m.category)
        assertEquals(setOf("hd", "vf"), m.tags)
        assertEquals(listOf(1000L, 2000L), listOf(m.addedAt, m.completedAt))
        f.parentFile.deleteTree()
    }
}
