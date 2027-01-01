package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.random.Random

/**
 * Ticket #112 (correctif 0008) : un tracker WebSocket (WebTorrent) silencieux ne doit pas bloquer
 * la fermeture de la session. libtorrent laissait en suspens, sans limite de temps, la connexion
 * en cours (tracker qui accepte la connexion TCP et ne répond pas) ou la fermeture polie
 * (tracker connecté qui ne renvoie jamais la trame de fermeture) : le fil réseau ne s'arrêtait
 * jamais et `delete_session` ne rendait pas la main.
 */
class FermetureWebSocketTest {
    /** Tracker qui accepte la connexion TCP et ne répond jamais (bloqué pendant la connexion). */
    @Test fun unTrackerWebSocketMuetNeBloquePasLaFermeture() = fermeture(poigneeDeMain = false)

    /** Tracker qui termine la poignée de main WebSocket, reçoit l'annonce, puis ne répond plus
     *  à rien, pas même à la trame de fermeture. */
    @Test fun unTrackerWebSocketConnecteMaisMuetNeBloquePasLaFermeture() = fermeture(poigneeDeMain = true)

    /** Même cas en wss:// (TLS) : tracker qui termine TLS et la poignée de main WebSocket, reçoit
     *  l'annonce, puis se tait, sans jamais répondre à la fermeture ni fermer TLS (ticket #112 :
     *  le correctif 0008 doit aussi borner la fermeture polie en TLS). */
    @Test fun unTrackerWssConnecteMaisMuetNeBloquePasLaFermeture() = fermeture(poigneeDeMain = true, tls = true)

    /** wss:// encore : le tracker répond à la trame de fermeture par la sienne, puis garde la
     *  connexion TCP ouverte sans jamais fermer TLS (pas de close_notify). */
    @Test fun unTrackerWssQuiNeFermePasTlsNeBloquePasLaFermeture() = fermeture(poigneeDeMain = true, tls = true, repondFermeture = true)

    /** Même chose en ws:// : réponse à la fermeture, puis connexion TCP laissée ouverte. */
    @Test fun unTrackerWebSocketQuiNeFermePasTcpNeBloquePasLaFermeture() = fermeture(poigneeDeMain = true, repondFermeture = true)

    private fun serveurTls(): ServerSocket {
        val dossier = Files.createTempDirectory("wss").toFile()
        val magasin = File(dossier, "cle.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(keytool, "-genkeypair", "-alias", "t", "-keyalg", "EC", "-groupname", "secp256r1",
            "-dname", "CN=127.0.0.1", "-ext", "SAN=ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
            "-keystore", magasin.path, "-storepass", "motdepasse", "-keypass", "motdepasse",
        ).redirectErrorStream(true).start()
        val sortie = p.inputStream.readBytes().decodeToString()
        assertTrue("keytool : $sortie", p.waitFor() == 0)
        val ks = KeyStore.getInstance("PKCS12").apply { magasin.inputStream().use { load(it, "motdepasse".toCharArray()) } }
        dossier.deleteTree()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "motdepasse".toCharArray()) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        return ctx.serverSocketFactory.createServerSocket(0, 50, InetAddress.getLoopbackAddress())
    }

    private fun fermeture(poigneeDeMain: Boolean, tls: Boolean = false, repondFermeture: Boolean = false) {
        val trou = if (tls) serveurTls() else ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val ouvertes = Collections.synchronizedList(mutableListOf<Socket>())
        val connecte = CountDownLatch(1)
        servir(trou, ouvertes, connecte, poigneeDeMain, repondFermeture)
        val root = Files.createTempDirectory("fermeture-ws").toFile()
        val src = File(root, "src").apply { mkdirs() }
        val file = File(src, "f.bin").apply { writeBytes(Random(112).nextBytes(256 * 1024)) }
        val url = "${if (tls) "wss" else "ws"}://127.0.0.1:${trou.localPort}/announce"
        val torrent = TorrentBuilder().path(file).addTracker(url, 0).generate().entry().bencode()
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
            webtorrent = true,
            // certificat de test auto-signé
            rawOverrides = if (tls) mapOf("validate_https_trackers" to "false") else emptyMap(),
        ))
        try {
            engine.start()
            runBlocking { engine.addTorrentBytes(torrent) }
            assertTrue("le tracker WebSocket n'a jamais été contacté", connecte.await(60, TimeUnit.SECONDS))
            val debut = System.nanoTime()
            val arret = Thread { engine.close() }.apply { isDaemon = true; start() }
            arret.join(60_000)
            val ms = (System.nanoTime() - debut) / 1_000_000
            val cas = cas(poigneeDeMain, tls, repondFermeture)
            println("Fermeture avec un tracker WebSocket $cas : ${if (arret.isAlive) "bloquée" else "$ms ms"}")
            assertTrue("fermeture bloquée par le tracker WebSocket $cas depuis $ms ms (#112)", !arret.isAlive)
            // 2 s au plus pour la fermeture polie de la WebSocket, plus le reste de la session
            assertTrue("fermeture trop lente : $ms ms", ms < 20_000)
            // connecté : la fermeture polie a bien attendu sa limite de 2 s (chemin connecté exercé)
            if (poigneeDeMain) assertTrue("fermeture polie non exercée : $ms ms", ms >= 1_500)
        } finally {
            ouvertes.forEach { runCatching { it.close() } }
            trou.close()
            root.deleteTree()
        }
    }

    private fun cas(poigneeDeMain: Boolean, tls: Boolean, repondFermeture: Boolean): String {
        val comportement = when {
            repondFermeture -> "qui répond à la fermeture sans fermer la connexion"
            poigneeDeMain -> "connecté mais muet"
            else -> "muet"
        }
        return comportement + if (tls) " (wss)" else ""
    }

    /** Accepte les connexions du faux tracker : sans [poigneeDeMain], la connexion TCP (ou TLS)
     *  reste muette ; avec, la poignée de main WebSocket est faite puis le tracker se tait, ou
     *  répond seulement à la trame de fermeture si [repondFermeture]. */
    private fun servir(
        trou: ServerSocket,
        ouvertes: MutableList<Socket>,
        connecte: CountDownLatch,
        poigneeDeMain: Boolean,
        repondFermeture: Boolean,
    ) = Thread {
        runCatching {
            while (true) {
                val s = trou.accept()
                ouvertes += s
                if (!poigneeDeMain) {
                    connecte.countDown()
                    continue
                }
                Thread {
                    runCatching {
                        (s as? SSLSocket)?.startHandshake()
                        val premier = accepterWebSocket(s)
                        if (premier >= 0) {
                            connecte.countDown()
                            if (repondFermeture) repondreFermeture(s, premier)
                        }
                    }
                }.apply { isDaemon = true; start() }
            }
        }
    }.apply { isDaemon = true; start() }

    /** Répond à la poignée de main WebSocket (RFC 6455), attend le premier octet d'une trame du
     *  client (l'annonce), puis ne lit ni n'écrit plus rien. Rend ce premier octet, ou -1 si
     *  l'annonce n'est pas arrivée. */
    private fun accepterWebSocket(s: Socket): Int {
        val entree = s.getInputStream()
        var cle = ""
        while (true) {
            val ligne = lireLigne(entree) ?: return -1
            if (ligne.isEmpty()) break
            if (ligne.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) cle = ligne.substringAfter(':').trim()
        }
        val accepte = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
            .digest((cle + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.ISO_8859_1)))
        val reponse = listOf("HTTP/1.1 101 Switching Protocols", "Upgrade: websocket", "Connection: Upgrade",
            "Sec-WebSocket-Accept: $accepte", "", "",
        ).joinToString("\r\n")
        s.getOutputStream().write(reponse.toByteArray(Charsets.ISO_8859_1))
        s.getOutputStream().flush()
        return entree.read()
    }

    /** Lit les trames du client (la première est déjà entamée par [accepterWebSocket]) ; à la
     *  trame de fermeture, renvoie la sienne, puis ne fait plus rien (connexion laissée ouverte). */
    private fun repondreFermeture(s: Socket, premierOctet: Int) {
        val e = s.getInputStream()
        var octet = premierOctet
        while (true) {
            val code = octet and 0x0F
            val l = e.read()
            if (l < 0) return
            var n = (l and 0x7F).toLong()
            if (n == 126L) n = ((e.read() shl 8) or e.read()).toLong()
            else if (n == 127L) { n = 0; repeat(8) { n = (n shl 8) or e.read().toLong() } }
            val masque = ByteArray(if (l and 0x80 != 0) 4 else 0).also { e.readNBytes(it, 0, it.size) }
            val charge = e.readNBytes(n.toInt())
            if (masque.isNotEmpty()) for (i in charge.indices) charge[i] = (charge[i].toInt() xor masque[i % 4].toInt()).toByte()
            if (code == 8) {
                s.getOutputStream().write(byteArrayOf(0x88.toByte(), charge.size.toByte()) + charge)
                s.getOutputStream().flush()
                Thread.sleep(Long.MAX_VALUE)
            }
            octet = e.read()
            if (octet < 0) return
        }
    }

    /** Une ligne d'en-tête HTTP, lue octet par octet pour ne rien consommer au-delà. */
    private fun lireLigne(entree: java.io.InputStream): String? {
        val b = StringBuilder()
        while (true) {
            val c = entree.read()
            if (c < 0) return null
            if (c == '\n'.code) return b.toString().removeSuffix("\r")
            b.append(c.toChar())
        }
    }
}
