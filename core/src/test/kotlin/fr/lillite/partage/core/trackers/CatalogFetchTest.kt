package fr.lillite.partage.core.trackers

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import fr.lillite.partage.core.files.deleteTree
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

/**
 * Ticket 82 : le robot du catalogue disait seulement « réponse refusée ». Il dit maintenant pourquoi
 * une liste ne donne rien (code HTTP, redirection vers un autre site), pour distinguer une liste
 * qui a déménagé d'une liste qui bloque les robots. Vrai serveur HTTPS local (certificat créé par
 * keytool pour « localhost »).
 */
class CatalogFetchTest {
    private lateinit var server: HttpsServer
    private lateinit var previous: SSLSocketFactory
    private lateinit var dir: File
    private val enormeBlocs = (TrackerLists.MAX_BYTES / (64 * 1024) + 2).toInt()
    private val body = "udp://tracker.example:1337/announce\n".toByteArray()

    @Before fun start() {
        dir = Files.createTempDirectory("catalogue-https").toFile()
        val store = File(dir, "cle.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "local", "-keyalg", "RSA", "-keysize", "2048",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2",
            "-storetype", "PKCS12", "-keystore", store.path, "-storepass", "motdepasse",
        ).redirectErrorStream(true).start()
        check(p.waitFor() == 0) { p.inputStream.bufferedReader().readText() }
        val ks = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, "motdepasse".toCharArray()) } }
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "motdepasse".toCharArray()) }.keyManagers,
            TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }.trustManagers,
            null,
        )
        server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = HttpsConfigurator(ctx)
        server.createContext("/liste") { ex -> ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) } }
        server.createContext("/bloquee") { ex -> ex.sendResponseHeaders(403, -1); ex.close() }
        server.createContext("/demenagee") { ex ->
            ex.responseHeaders.add("Location", "https://ailleurs.example/liste")
            ex.sendResponseHeaders(301, -1); ex.close()
        }
        server.createContext("/meme-site") { ex ->
            ex.responseHeaders.add("Location", "/liste")
            ex.sendResponseHeaders(302, -1); ex.close()
        }
        server.createContext("/vers-http") { ex ->
            ex.responseHeaders.add("Location", "http://localhost:${server.address.port}/liste")
            ex.sendResponseHeaders(302, -1); ex.close()
        }
        server.createContext("/boucle") { ex ->
            ex.responseHeaders.add("Location", "/boucle")
            ex.sendResponseHeaders(302, -1); ex.close()
        }
        server.createContext("/enorme") { ex ->
            // Envoi par morceaux, sans taille annoncée : la limite doit valoir aussi pour le corps lu.
            ex.sendResponseHeaders(200, 0)
            ex.responseBody.use { out -> val bloc = ByteArray(64 * 1024); repeat(enormeBlocs) { out.write(bloc) } }
        }
        server.start()
        previous = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(ctx.socketFactory)
    }

    @After fun stop() {
        HttpsURLConnection.setDefaultSSLSocketFactory(previous)
        server.stop(0)
        dir.deleteTree()
    }

    private fun url(path: String) = "https://localhost:${server.address.port}$path"

    @Test fun aListThatAnswersGivesItsBodyAndNoReason() {
        val f = CatalogLoader.fetch(url("/liste"))
        assertArrayEquals(body, f.body)
        assertNull(f.reason)
        assertArrayEquals(body, CatalogLoader.httpsGet(url("/liste")))
    }

    @Test fun aRefusedListSaysItsHttpCode() {
        val f = CatalogLoader.fetch(url("/bloquee"))
        assertNull(f.body)
        assertEquals("HTTP 403 Forbidden", f.reason)
    }

    @Test fun aListThatMovedToAnotherSiteSaysWhere() {
        val f = CatalogLoader.fetch(url("/demenagee"))
        assertNull(f.body)
        assertEquals("redirigée vers un autre site : https://ailleurs.example/liste", f.reason)
    }

    @Test fun aRedirectionOnTheSameSiteIsStillFollowed() {
        assertArrayEquals(body, CatalogLoader.fetch(url("/meme-site")).body)
    }

    @Test fun aListOutsideHttpsIsRefusedWithItsReason() {
        val f = CatalogLoader.fetch("http://localhost:1/liste")
        assertNull(f.body)
        assertEquals("adresse hors HTTPS (http://localhost:1/liste)", f.reason)
    }

    @Test fun aRedirectionToPlainHttpOnTheSameSiteIsRefused() {
        val f = CatalogLoader.fetch(url("/vers-http"))
        assertNull(f.body)
        assertEquals("adresse hors HTTPS (http://localhost:${server.address.port}/liste)", f.reason)
    }

    @Test fun endlessRedirectionsStop() {
        val f = CatalogLoader.fetch(url("/boucle"))
        assertNull(f.body)
        assertEquals("trop de redirections", f.reason)
    }

    @Test fun aTooLargeListIsRefusedEvenWithoutAnnouncedSize() {
        val f = CatalogLoader.fetch(url("/enorme"))
        assertNull(f.body)
        assertEquals("trop grande", f.reason)
    }
}
