package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * PF-D4 : chaque réglage de kotlinx.serialization (`Json { … }`) est construit une fois, dans une
 * propriété, jamais à chaque appel : un `Json` neuf reperd le cache de ses sérialiseurs. Les gros
 * fichiers (index DHT local, éléments du Flux) sont des lignes JSON lues une à une, jamais tout
 * le fichier en mémoire.
 */
class JsonPartageTest {
    private val racine = File("..").canonicalFile
    private val dossiers = listOf("app", "core", "net-ed2k", "net-bittorrent", "net-i2p", "search").map { File(racine, "$it/src/main/kotlin") }

    @Test fun jsonConstruitUneFois() {
        val propriete = Regex("""^(private |internal |protected |public )?(val|var) \w+(: Json)? = Json \{""")
        val ailleurs = dossiers.filter { it.isDirectory }.flatMap { d ->
            d.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
                f.readLines().map { it.trim() }.filter { " Json {" in it }
                    .filterNot { propriete.containsMatchIn(it) || it.startsWith("internal object Json") }.map { "${f.name}: $it" }
            }
        }
        assertEquals("Json construit ailleurs que dans une propriété", emptyList<String>(), ailleurs)
    }

    @Test fun grosFichiersLusLigneALigne() {
        val dht = File(racine, "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/DhtIndex.kt").readText()
        val flux = File(racine, "core/src/main/kotlin/fr/lillite/partage/core/feed/FeedStore.kt").readText()
        assertEquals(true, "file.forEachLine { l -> runCatching { json.decodeFromString(DhtEntry.serializer(), l)" in dht)
        assertEquals(true, "json.decodeFromString(FeedItem.serializer(), line)" in flux)
    }
}
