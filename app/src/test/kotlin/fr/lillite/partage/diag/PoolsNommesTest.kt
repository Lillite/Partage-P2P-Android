package fr.lillite.partage.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PF-D3 : chaque réserve de fils créée par l'appli nomme ses fils (le Journal, les rapports de
 * plantage et le diagnostic disent alors qui travaille) et n'en fait pas des fils d'avant-plan qui
 * retiendraient la fermeture. L'audit du 23 déc. n'a abaissé aucun parallélisme : les réserves à un
 * fil sont des écritures en série voulues (réglages, Journal, messages), les autres gardent leur taille.
 */
class PoolsNommesTest {
    /** Une création de réserve : Executors.newX(…) ou newX { … }, ThreadPoolExecutor(…) ou sa version planifiée. */
    private val creation = Regex("""(Executors\.new\w+|ThreadPoolExecutor)\s*[({]""")

    /** Les créations sans nom de fil ou sans fil d'arrière-plan, la ligne et les 3 suivantes lues ensemble. */
    internal fun sansNom(lignes: List<String>): List<String> = lignes.indices
        .filter { i -> lignes[i].trim().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("import ") && creation.containsMatchIn(it) } }
        .filterNot { i -> lignes.subList(i, minOf(lignes.size, i + 4)).joinToString(" ").let { it.contains("Thread(r, \"") && it.contains("isDaemon = true") } }
        .map { lignes[it].trim() }

    private fun vues(lignes: List<String>) = lignes.count { l -> l.trim().let { !it.startsWith("import ") && !it.startsWith("//") && creation.containsMatchIn(it) } }

    @Test
    fun chaqueReserveNommeSesFils() {
        var vues = 0
        val fautes = SourcesDuDepot.fichiers().flatMap { f ->
            val l = f.readLines()
            vues += vues(l)
            sansNom(l).map { "${f.relativeTo(SourcesDuDepot.racine)} : $it" }
        }
        assertTrue("trop peu de réserves vues ($vues) : le contrôle ne lit plus les sources", vues >= 10)
        assertEquals(emptyList<String>(), fautes)
    }

    @Test
    fun leControleVoitUneReserveSansNom() {
        val nomme = "val q = Executors.newSingleThreadExecutor { r -> Thread(r, \"x\").apply { isDaemon = true } }"
        assertEquals(1, vues(listOf(nomme)))
        assertEquals(emptyList<String>(), sansNom(listOf(nomme)))
        // nommé sur les lignes suivantes : vu et accepté
        assertEquals(emptyList<String>(), sansNom(listOf("val w = ThreadPoolExecutor(0, 6, 30, s, q) { r ->", "    Thread(r, \"liens\").apply { isDaemon = true }", "}")))
        // sans nom, entre parenthèses ou avec un lambda qui ne nomme rien
        assertEquals(2, sansNom(listOf("val p = Executors.newFixedThreadPool(4)", "", "", "", "val t = Executors.newSingleThreadExecutor { r -> Thread(r) }")).size)
    }
}
