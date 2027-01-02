package fr.lillite.partage.search.rd

import fr.lillite.partage.search.FallbackDns
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.net.UnknownHostException

/**
 * Cahier RD, lignes RD-1 et RD-3, rejouées dans le laboratoire « réseaux difficiles »
 * (.github/scripts/reseaux-difficiles) : le DNS du réseau ment vraiment, par de vrais paquets.
 * Hors du laboratoire ces tests sont ignorés ; le robot qui monte le laboratoire échoue
 * s'il en voit un seul ignoré, pour qu'un test vide ne compte jamais comme réussi.
 */
class ReseauxDifficilesDnsTest {
    @Before fun dansLeLaboratoire() = assumeTrue("hors du laboratoire RD", LaboRd.dansLeLaboratoire)

    private fun mode(m: String) = LaboRd.mode(m)

    private fun resolu(nom: String) = FallbackDns(listOf(LaboRd.doh), Dns.SYSTEM).lookup(nom).map { it.hostAddress }

    @Test fun rd1LeReseauRepondSaPropreMachine() {
        for (m in listOf("boucle", "zero")) {
            mode(m)
            // Contrôle inverse : le DNS du réseau ment réellement.
            val menteur = Dns.SYSTEM.lookup("site-$m.exemple").map { it.hostAddress }
            assertTrue("$m : le laboratoire ne ment pas ($menteur)", menteur.all { it.startsWith("127.") || it == "0.0.0.0" || it == "::1" || it == "0:0:0:0:0:0:0:1" || it == "0:0:0:0:0:0:0:0" })
            assertTrue(m, "203.0.113.10" in resolu("site-$m.exemple"))
        }
    }

    @Test fun rd3LeDnsDuReseauSeTait() {
        mode("muet")
        val debut = System.nanoTime()
        val r = resolu("site-muet.exemple")
        val ms = (System.nanoTime() - debut) / 1_000_000
        assertTrue("203.0.113.10" in r)
        assertTrue("repli en $ms ms (5 000 au plus)", ms < 5_000)
    }

    /**
     * RD-3 : un nom que ni le réseau ni le DNS chiffré ne connaissent reste inconnu. Nom ordinaire
     * (pas « .invalid », refusé par l'appli avant toute question) ; contrôle inverse : le DNS du
     * réseau répond bien « inexistant ».
     */
    @Test fun rd3UnNomQuiNExistePasResteInconnu() {
        mode("nxdomain")
        val systeme = runCatching { Dns.SYSTEM.lookup("absent.inconnu") }.exceptionOrNull()
        assertTrue("le DNS du réseau doit répondre « inexistant » ($systeme)", systeme is UnknownHostException)
        val e = runCatching { resolu("absent.inconnu") }.exceptionOrNull()
        assertEquals(UnknownHostException::class.java, e?.javaClass)
    }

    @Test fun rd1UneVraieReponseNePassePasParLeDnsChiffre() {
        mode("normal")
        assertEquals(listOf(LaboRd.SITES), FallbackDns(listOf("http://203.0.113.53:1/jamais"), Dns.SYSTEM).lookup("site.exemple").map { it.hostAddress }.filter { '.' in it })
    }
}
