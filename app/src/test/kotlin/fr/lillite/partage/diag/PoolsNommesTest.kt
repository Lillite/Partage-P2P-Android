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
    private val creation = Regex("""Executors\.new\w+\(""")

    internal fun sansNom(lignes: List<String>): List<String> = lignes.map { it.trim() }
        .filter { !it.startsWith("//") && !it.startsWith("*") && creation.containsMatchIn(it) }
        .filterNot { it.contains("Thread(r, \"") && it.contains("isDaemon = true") }

    @Test
    fun chaqueReserveNommeSesFils() {
        var vues = 0
        val fautes = SourcesDuDepot.fichiers().flatMap { f ->
            val l = f.readLines()
            vues += l.count { creation.containsMatchIn(it) }
            sansNom(l).map { "${f.relativeTo(SourcesDuDepot.racine)} : $it" }
        }
        assertTrue("trop peu de réserves vues ($vues) : le contrôle ne lit plus les sources", vues >= 10)
        assertEquals(emptyList<String>(), fautes)
    }

    @Test
    fun leControleVoitUneReserveSansNom() {
        assertEquals(1, sansNom(listOf("val p = Executors.newFixedThreadPool(4)", "val q = Executors.newSingleThreadExecutor { r -> Thread(r, \"x\").apply { isDaemon = true } }")).size)
    }
}
