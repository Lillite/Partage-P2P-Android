package fr.lillite.partage

import fr.lillite.partage.core.SealedFields
import fr.lillite.partage.search.IndexerImport
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RS-18 : les indexeurs d'un Prowlarr ou d'un Jackett importés, un par source, clé scellée. */
class ImportedIndexersTest {
    private val found = listOf(
        IndexerImport.Found("1", "Site public", "http://nas:9696/1/api", private = false),
        IndexerImport.Found("2", "Site privé", "http://nas:9696/2/api", private = true),
        IndexerImport.Found("2", "Site privé (doublon)", "http://nas:9696/2/api", private = true),
    )

    @Test fun eachIndexerBecomesItsOwnTorznabSourceSwitchedOn() {
        val added = importedIndexers(emptyList(), found, "Prowlarr", "cle-42")
        assertEquals(listOf("Site public (Prowlarr)", "Site privé (Prowlarr)"), added.map { it.name })
        assertTrue(added.all { it.kind == "torznab" && it.enabled && it.apiKey == "cle-42" })
    }

    @Test fun anIndexerAlreadyThereIsKeptAsItIs() {
        val mine = Indexer("Mon nom", "http://nas:9696/1/api", "ancienne", enabled = false)
        val added = importedIndexers(listOf(mine), found, "Prowlarr", "cle-42")
        assertEquals(listOf("http://nas:9696/2/api"), added.map { it.url })
    }

    @Test fun theImportedKeysAreSealedLikeTheOthers() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val s = UserSettings(indexers = importedIndexers(emptyList(), found, "Jackett", "cle-importee-42"))
        val stored = SealedFields.seal(json.encodeToString(UserSettings.serializer(), s), { b -> b.reversedArray() + 1 })
        assertFalse(stored.contains("cle-importee-42"))
    }
}
