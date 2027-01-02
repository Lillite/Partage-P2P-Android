package fr.lillite.partage.search

import fr.lillite.partage.core.net.NetGuard
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * DG-80 : un DNS du réseau qui ne répond pas n'est plus attendu jusqu'à l'abandon du système (10 s) :
 * le DNS chiffré est demandé en même temps après le délai de grâce, aux mêmes conditions qu'avant.
 */
class DnsMuetTest {
    private val grace = 1_000L
    private val libere = CountDownLatch(1)

    @After fun fin() {
        libere.countDown()
        NetGuard.blocked = null
    }

    /** Le DNS chiffré : répond [ip] (ou rien), après [retard] ms. */
    private fun doh(ip: String? = "203.0.113.7", retard: Long = 0): MockWebServer = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val b = if (ip != null && request.url.queryParameter("type") == "A")
                    MockResponse.Builder().body("""{"Status":0,"Answer":[{"name":"x","type":1,"TTL":120,"data":"$ip"}]}""")
                else MockResponse.Builder().body("""{"Status":0}""")
                return b.headersDelay(retard, TimeUnit.MILLISECONDS).build()
            }
        }
        start()
    }

    /** Noms qui ne doivent jamais sortir vers le DNS chiffré. */
    private val locaux = listOf(
        "site.i2p", "x.invalid", "localhost", "foo.localhost", "nas", "nas.local", "NAS.LOCAL.", "nas.lan",
        "x.home.arpa", "192.168.1.20", "2001:db8::1", "fe80::1%wlan0",
    )

    /** Un DNS du système qui se tait jusqu'à la fin du test (ou [apres] ms, puis répond [ip]). */
    private fun muet(apres: Long = Long.MAX_VALUE, ip: String = "198.51.100.1", appels: AtomicInteger = AtomicInteger()) = Dns {
        appels.incrementAndGet()
        if (libere.await(apres, TimeUnit.MILLISECONDS)) {
            throw UnknownHostException(it)
        }
        listOf(InetAddress.getByName(ip))
    }

    private fun dns(serveur: MockWebServer, systeme: Dns) =
        FallbackDns(listOf(serveur.url("/dns-query").toString()), systeme, grace = grace)

    private fun chrono(f: () -> Unit): Long {
        val t = System.nanoTime()
        f()
        return (System.nanoTime() - t) / 1_000_000
    }

    @Test fun unDnsMuetNEstPlusAttenduJusquAuBout() = doh().use { s ->
        var a: List<String> = emptyList()
        val ms = chrono { a = dns(s, muet()).lookup("site.example").map { it.hostAddress } }
        assertEquals(listOf("203.0.113.7"), a)
        assertTrue("réponse en $ms ms : le délai de grâce puis le DNS chiffré", ms in grace..grace + 2_000)
    }

    @Test fun unDnsRapideNeFaitJamaisPartirLeDnsChiffre() = doh().use { s ->
        val a = dns(s, Dns { listOf(InetAddress.getByName("198.51.100.1")) }).lookup("site.example")
        assertEquals(listOf("198.51.100.1"), a.map { it.hostAddress })
        assertEquals("aucune question au DNS chiffré", 0, s.requestCount)
    }

    @Test fun uneReponseTardiveDuSystemeResteAcceptee() = doh(ip = null).use { s ->
        // Le DNS chiffré ne connaît rien : la réponse du téléphone, arrivée après le délai, est prise.
        val a = dns(s, muet(apres = grace * 3)).lookup("site.example")
        assertEquals(listOf("198.51.100.1"), a.map { it.hostAddress })
    }

    /** DG-61 dans la course : le téléphone répond 127.0.0.1 juste après le délai, avant le DNS chiffré. */
    @Test fun uneReponseDeBlocageNEstPasUtilisable() {
        doh(retard = 500).use { s ->
            val a = dns(s, muet(apres = grace + 50, ip = "127.0.0.1")).lookup("site.example")
            assertEquals(listOf("203.0.113.7"), a.map { it.hostAddress })
        }
        doh(ip = null, retard = 500).use { s ->
            val e = runCatching { dns(s, muet(apres = grace + 50, ip = "127.0.0.1")).lookup("autre.example") }.exceptionOrNull()
            assertTrue("rien d'utilisable : $e", e is UnknownHostException)
        }
    }

    @Test fun unReseauMuetNEstPasAttenduAChaqueNom() = doh().use { s ->
        val d = dns(s, muet())
        d.lookup("un.example")
        val ms = chrono { d.lookup("deux.example") }
        assertTrue("le deuxième nom n'attend pas le délai de grâce ($ms ms)", ms < grace - 200)
    }

    /** Pendant un silence, une adresse déjà obtenue en DNS chiffré sert, sans nouvelle question. */
    @Test fun laMemoireDuDnsChiffreSertPendantUnSilence() = doh().use { s ->
        val d = dns(s, muet())
        d.lookup("un.example")
        val avant = s.requestCount
        assertEquals(listOf("203.0.113.7"), d.lookup("un.example").map { it.hostAddress })
        assertEquals("aucune nouvelle question", avant, s.requestCount)
    }

    @Test fun unNouveauReseauNEstPasSupposeMuet() = doh().use { s ->
        val appels = AtomicInteger()
        val d = dns(s, muet(appels = appels))
        d.lookup("un.example")
        d.networkChanged()
        val avant = s.requestCount
        val ms = chrono { d.lookup("deux.example") }
        assertTrue("après un changement de réseau, le délai de grâce revient ($ms ms)", ms >= grace)
        assertTrue(s.requestCount > avant)
        assertEquals("le téléphone est interrogé pour chaque nom", 2, appels.get())
    }

    @Test fun lesNomsQuiNeDoiventPasSortirNeSontJamaisDemandes() = doh().use { s ->
        // Téléphone lent, téléphone qui échoue tout de suite (le chemin qui fuyait sur main), téléphone
        // qui répond une adresse de blocage : aucun de ces noms ne part, ni par lookup ni par distrust.
        for (telephone in listOf(muet(apres = grace + 200), Dns { throw UnknownHostException(it) },
            Dns { listOf(InetAddress.getByName("127.0.0.1")) },
        )) {
            val d = dns(s, telephone)
            for (nom in locaux) {
                runCatching { d.lookup(nom) }
                runCatching { d.distrust(nom) }
            }
        }
        assertEquals("aucun de ces noms envoyé au DNS chiffré", 0, s.requestCount)
    }

    @Test fun laCoupureDeLAppliEmpecheLeDnsChiffre() = doh().use { s ->
        NetGuard.blocked = { "VPN exigé, absent" }
        for (telephone in listOf(muet(apres = grace + 200), Dns { throw UnknownHostException(it) })) {
            runCatching { dns(s, telephone).lookup("site.example") }
        }
        assertEquals("le DNS chiffré respecte la coupure (VPN exigé)", 0, s.requestCount)
    }

    /** La coupure pendant une course arrête la question en cours, et la recherche de nom se termine. */
    @Test fun laCoupurePendantUneCourseArreteLaQuestion() = doh(retard = 20_000).use { s ->
        val d = dns(s, Dns { throw UnknownHostException(it) })
        val fin = CountDownLatch(1)
        Thread {
            runCatching { d.lookup("site.example") }
            fin.countDown()
        }.start()
        while (s.requestCount == 0) Thread.sleep(20)
        d.cut()
        assertTrue("la recherche de nom se termine après la coupure", fin.await(5, TimeUnit.SECONDS))
    }
}
