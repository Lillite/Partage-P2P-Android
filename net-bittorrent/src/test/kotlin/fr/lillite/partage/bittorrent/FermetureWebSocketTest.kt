package fr.lillite.partage.bittorrent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    private fun fermeture(poigneeDeMain: Boolean) {
        val trou = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val ouvertes = Collections.synchronizedList(mutableListOf<Socket>())
        val connecte = CountDownLatch(1)
        Thread {
            runCatching {
                while (true) {
                    val s = trou.accept()
                    ouvertes += s
                    if (poigneeDeMain) Thread { runCatching { if (accepterWebSocket(s)) connecte.countDown() } }.apply { isDaemon = true; start() }
                    else connecte.countDown()
                }
            }
        }.apply { isDaemon = true; start() }
        val root = Files.createTempDirectory("fermeture-ws").toFile()
        val src = File(root, "src").apply { mkdirs() }
        val file = File(src, "f.bin").apply { writeBytes(Random(112).nextBytes(256 * 1024)) }
        val url = "ws://127.0.0.1:${trou.localPort}/announce"
        val torrent = TorrentBuilder().path(file).addTracker(url, 0).generate().entry().bencode()
        val engine = TorrentEngine(File(root, "data"), File(root, "dl"), BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
            webtorrent = true,
        ))
        try {
            engine.start()
            runBlocking { engine.addTorrentBytes(torrent) }
            assertTrue("le tracker WebSocket n'a jamais été contacté", connecte.await(60, TimeUnit.SECONDS))
            val debut = System.nanoTime()
            val arret = Thread { engine.close() }.apply { isDaemon = true; start() }
            arret.join(60_000)
            val ms = (System.nanoTime() - debut) / 1_000_000
            val cas = if (poigneeDeMain) "connecté mais muet" else "muet"
            println("Fermeture avec un tracker WebSocket $cas : ${if (arret.isAlive) "bloquée" else "$ms ms"}")
            assertTrue("fermeture bloquée par le tracker WebSocket $cas depuis $ms ms (#112)", !arret.isAlive)
            // 2 s au plus pour la fermeture polie de la WebSocket, plus le reste de la session
            assertTrue("fermeture trop lente : $ms ms", ms < 20_000)
            // connecté : la fermeture polie a bien attendu sa limite de 2 s (chemin connecté exercé)
            if (poigneeDeMain) assertTrue("fermeture polie non exercée : $ms ms", ms >= 1_500)
        } finally {
            ouvertes.forEach { runCatching { it.close() } }
            trou.close()
            root.deleteRecursively()
        }
    }

    /** Répond à la poignée de main WebSocket (RFC 6455), attend le premier octet d'une trame du
     *  client (l'annonce), puis ne lit ni n'écrit plus rien. Vrai si l'annonce est arrivée. */
    private fun accepterWebSocket(s: Socket): Boolean {
        val entree = s.getInputStream()
        var cle = ""
        while (true) {
            val ligne = lireLigne(entree) ?: return false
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
        return entree.read() >= 0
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
