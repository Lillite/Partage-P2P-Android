package fr.lillite.partage.search.rd

import okhttp3.Dns
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Cahier RD, ligne RD-3 (mesure) : justification du délai de grâce de 1,5 s du DNS muet (DG-80,
 * PR 519). Sous les liens lents du laboratoire (3G, satellite, gigue), le DNS du réseau, qui
 * répond, doit répondre bien avant 1,5 s : sinon le DNS chiffré partirait pour rien à chaque nom.
 * Sous 10 % de pertes, une question perdue attend la relance du système (5 s) : c'est justement le
 * cas que le délai de grâce traite ; la mesure est seulement écrite.
 */
class ReseauxDifficilesDelaiDnsTest {
    @Before fun dansLeLaboratoire() = assumeTrue("hors du laboratoire RD", LaboRd.dansLeLaboratoire)

    private fun mesurer(profil: String, n: Int): List<Long> {
        LaboRd.mode("normal")
        LaboRd.commande("profil", profil)
        try {
            // Un nom neuf à chaque fois : la JVM garde les réponses 30 s.
            return (1..n).map { i ->
                val debut = System.nanoTime()
                runCatching { Dns.SYSTEM.lookup("delai-$profil-$i.exemple") }
                (System.nanoTime() - debut) / 1_000_000
            }.sorted()
        } finally {
            LaboRd.commande("profil", "normal")
        }
    }

    private fun rang(v: List<Long>, p: Double) = v[((v.size - 1) * p).toInt()]

    @Test fun rd3LeDelaiDeGraceLaisseRepondreLesLiensLents() {
        val grace = 1_500L // SilentDnsRace.GRACE_MS (DG-80)
        for (profil in listOf("3g", "satellite", "gigue")) {
            val v = mesurer(profil, 15)
            println("RD-3 mesure $profil : médiane ${rang(v, 0.5)} ms, 90e centile ${rang(v, 0.9)} ms, max ${v.last()} ms")
            assertTrue("$profil : le DNS du réseau répond après le délai de grâce ($v)", rang(v, 0.9) < grace / 2)
        }
        val v = mesurer("pertes", 15)
        println("RD-3 mesure pertes : médiane ${rang(v, 0.5)} ms, 90e centile ${rang(v, 0.9)} ms, max ${v.last()} ms")
    }
}
