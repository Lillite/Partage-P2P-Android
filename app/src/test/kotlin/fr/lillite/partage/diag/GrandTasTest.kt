package fr.lillite.partage.diag

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * PF-E5 : l'appli ne demande pas de grand tas (android:largeHeap) sans mesure qui le justifie.
 * Mesuré le 23 déc. : le seul manque de mémoire vu (ticket #192, 192 Mo) venait d'un import GeoIP
 * corrigé à la source (PF-D10) ; les mesures de mémoire de la CI (démarrage, onglets, recherche)
 * restent loin de la limite. Un grand tas cacherait ce genre de défaut au lieu de le corriger.
 */
class GrandTasTest {
    @Test
    fun pasDeGrandTasSansMesure() {
        val manifeste = File(SourcesDuDepot.racine, "app/src/main/AndroidManifest.xml")
        assertTrue("manifeste introuvable : $manifeste", manifeste.isFile)
        assertFalse(
            "android:largeHeap demandé : il faut une mesure qui le justifie (ORIGINES, PF-E5)",
            Regex("""largeHeap\s*=\s*"true"""").containsMatchIn(manifeste.readText()),
        )
    }
}
