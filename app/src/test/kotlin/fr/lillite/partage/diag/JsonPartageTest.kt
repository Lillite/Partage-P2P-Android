package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PF-D4 : chaque réglage de kotlinx.serialization (`Json { … }`) est construit une fois, dans une
 * propriété, jamais à chaque appel : un `Json` neuf reperd le cache de ses sérialiseurs. Les gros
 * fichiers (index DHT local, éléments du Flux) sont des lignes JSON lues une à une, jamais tout
 * le fichier en mémoire.
 */
class JsonPartageTest {
    /** `Json {`, nom court ou complet (`kotlinx.serialization.json.Json {`). */
    private val construit = Regex("""(^|[^\w])Json \{""")

    /** Un texte entre guillemets, ses accolades ne comptent pas. */
    private val texte = Regex(""""(\\.|[^"\\])*"""")

    /**
     * Les `Json {` construits dans le corps d'une fonction, dans un fichier Kotlin : suit les blocs
     * ouverts (fonction, type, autre) ligne par ligne. Une propriété de fichier, de classe ou
     * d'objet (compagnon compris) est permise ; un `Json {` sous une `fun` ne l'est pas.
     */
    internal fun dansUneFonction(lignes: List<String>): List<String> {
        val blocs = ArrayDeque<Boolean>() // true = corps de fonction
        val trouves = ArrayList<String>()
        for (brute in lignes) {
            val l = brute.trim()
            if (l.startsWith("//") || l.startsWith("*") || l.startsWith("/*")) continue
            val sansTextes = l.replace(texte, "\"\"")
            val estFonction = Regex("""(^|\s)fun\s""").containsMatchIn(sansTextes)
            // dans un corps de fonction, ou une fonction d'une expression (`fun f() = Json { … }`)
            if (construit.containsMatchIn(l) && (blocs.any { it } || estFonction)) trouves += l
            var premiere = true
            for (c in sansTextes) {
                when (c) {
                    '{' -> {
                        blocs.addLast(estFonction && premiere)
                        premiere = false
                    }

                    '}' -> blocs.removeLastOrNull()
                }
            }
        }
        return trouves
    }

    @Test fun jsonConstruitUneFois() {
        val ailleurs = SourcesDuDepot.fichiers().filter { it.extension == "kt" }.flatMap { f ->
            dansUneFonction(f.readLines()).map { "${f.name}: $it" }
        }
        assertEquals("Json construit dans une fonction, à chaque appel", emptyList<String>(), ailleurs)
    }

    /** Le contrôle voit bien un Json construit dans une fonction, et laisse les propriétés. */
    @Test fun leControleVoitUnJsonDansUneFonction() {
        val source = """
            object A {
                private val json = Json { ignoreUnknownKeys = true }
                companion object { val b = kotlinx.serialization.json.Json { prettyPrint = true } }
                fun lire(s: String): X {
                    val local = kotlinx.serialization.json.Json { encodeDefaults = true }
                    return local.decodeFromString(s)
                }
                fun court() = Json { isLenient = true }.encodeToString(1)
            }
        """.trimIndent().lines()
        assertEquals(
            listOf(
                "val local = kotlinx.serialization.json.Json { encodeDefaults = true }",
                "fun court() = Json { isLenient = true }.encodeToString(1)",
            ),
            dansUneFonction(source),
        )
    }

    @Test fun grosFichiersLusLigneALigne() {
        val racine = SourcesDuDepot.racine
        val dht = File(racine, "net-bittorrent/src/main/kotlin/fr/lillite/partage/bittorrent/DhtIndex.kt").readText()
        // PF-E7: the log of the Flux is read by FeedLog (in memory) and by FeedDb (its conversion and merges)
        val flux = File(racine, "core/src/main/kotlin/fr/lillite/partage/core/feed/FeedLog.kt").readText()
        val base = File(racine, "core/src/main/kotlin/fr/lillite/partage/core/feed/FeedDb.kt").readText()
        assertTrue("l'index DHT doit être lu ligne à ligne (forEachLine)", Regex("""forEachLine \{[^}]*DhtEntry\.serializer\(\)""").containsMatchIn(dht))
        val lineByLine = Regex("""useLines \{[\s\S]{0,400}FeedItem\.serializer\(\), line\)""")
        assertTrue("le Flux doit décoder ses éléments ligne par ligne (useLines)", lineByLine.containsMatchIn(flux))
        assertTrue("la base du Flux doit lire le journal ligne par ligne (useLines)", lineByLine.containsMatchIn(base))
    }
}
