package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * Ticket #112, second chemin : deux sessions qui se trouvent par un tracker WebTorrent et
 * échangent en WebRTC ne doivent pas bloquer leur fermeture. Le tracker est local (ws://), il
 * relaie les offres et les réponses comme un vrai tracker WebTorrent ; TCP et uTP sont coupés,
 * le seul chemin entre les deux sessions est donc WebRTC.
 */
class FermetureWebRtcTest {
    @Test fun uneSessionWebRtcSeFermeApresLeTransfert() = repeat(3) { scenario(pendantLeTransfert = false) }

    @Test fun uneSessionWebRtcSeFermePendantLeTransfert() = repeat(3) { scenario(pendantLeTransfert = true) }

    /** Offres WebRTC envoyées au tracker et jamais servies (aucun autre pair), serveur STUN
     *  par défaut : la session se ferme avec ses connexions WebRTC encore en préparation. */
    @Test fun desOffresWebRtcSansReponseNeBloquentPasLaFermeture() = repeat(3) {
        val tracker = TrackerWebTorrent()
        val root = Files.createTempDirectory("fermeture-offres").toFile()
        val dir = File(root, "dl").apply { mkdirs() }
        val file = File(dir, "f.bin").apply { writeBytes(Random(it).nextBytes(256 * 1024)) }
        val torrent = TorrentBuilder().path(file).addTracker(tracker.url, 0).generate().entry().bencode()
        val e = TorrentEngine(File(root, "data"), dir, BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false, webtorrent = true,
        ))
        try {
            e.start()
            runBlocking { e.addTorrentBytes(torrent) }
            assertTrue("aucune offre WebRTC reçue par le tracker", waitFor(60) { tracker.offresRecues > 0 })
            fermer("pair seul, offres en attente", e)
        } finally {
            tracker.close()
            root.deleteRecursively()
        }
    }

    private fun scenario(pendantLeTransfert: Boolean) {
        val tracker = TrackerWebTorrent()
        val root = Files.createTempDirectory("fermeture-rtc").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val taille = if (pendantLeTransfert) 64 else 4
        val file = File(seedDir, "f.bin").apply { outputStream().use { o -> val r = Random(112); repeat(taille) { o.write(r.nextBytes(1024 * 1024)) } } }
        val torrent = TorrentBuilder().path(file).addTracker(tracker.url, 0).generate().entry().bencode()
        fun reglages() = BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
            webtorrent = true, webtorrentStunServer = "", utpOutgoing = false, utpIncoming = false,
            rawOverrides = mapOf("enable_outgoing_tcp" to "false", "enable_incoming_tcp" to "false"),
        )
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, reglages())
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), reglages())
        try {
            seeder.start(); leecher.start()
            val id = runBlocking { seeder.addTorrentBytes(torrent) }
            waitFor(120) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            runBlocking { leecher.add(Links.parse("magnet:?xt=urn:btih:$id&tr=${tracker.url}")!!) }
            val seuil = if (pendantLeTransfert) 0.05f else 1f
            val atteint = waitFor(120) { leecher.transfers.value.any { it.id == id && it.progress >= seuil } }
            println("WebRTC : offres relayées ${tracker.offres}, réponses relayées ${tracker.reponses}, " +
                "progression ${leecher.transfers.value.firstOrNull { it.id == id }?.progress}")
            assertTrue("aucun échange WebRTC entre les deux sessions (offres ${tracker.offres}, réponses ${tracker.reponses})", atteint)
            fermer("seeder", seeder)
            fermer("leecher", leecher)
        } finally {
            tracker.close()
            root.deleteRecursively()
        }
    }

    private fun waitFor(seconds: Int, condition: () -> Boolean): Boolean {
        val fin = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < fin) {
            if (condition()) return true
            Thread.sleep(100)
        }
        return condition()
    }

    private fun fermer(nom: String, e: TorrentEngine) {
        val debut = System.nanoTime()
        val arret = Thread { e.close() }.apply { isDaemon = true; start() }
        arret.join(60_000)
        val ms = (System.nanoTime() - debut) / 1_000_000
        println("Fermeture WebRTC ($nom) : ${if (arret.isAlive) "bloquée" else "$ms ms"}")
        assertTrue("fermeture du $nom bloquée depuis $ms ms avec une connexion WebRTC (#112)", !arret.isAlive)
    }

    /** Tracker WebTorrent minimal : annonces, relais des offres vers les autres pairs du même
     *  torrent, relais des réponses vers le pair visé (to_peer_id). */
    private class TrackerWebTorrent : AutoCloseable {
        private val serveur = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val url = "ws://127.0.0.1:${serveur.localPort}/announce"
        private val pairs = CopyOnWriteArrayList<Pair>()

        @Volatile var offres = 0

        @Volatile var reponses = 0

        @Volatile var offresRecues = 0

        private class Pair(val s: Socket) {
            @Volatile var infoHash: JsonElement? = null

            @Volatile var peerId: JsonElement? = null

            fun envoyer(o: JsonObject) = synchronized(this) { ecrireTrame(s.getOutputStream(), o.toString().toByteArray()) }
        }

        init {
            Thread {
                runCatching {
                    while (true) {
                        val p = Pair(serveur.accept())
                        pairs += p
                        Thread { runCatching { servir(p) }; pairs -= p; runCatching { p.s.close() } }.apply { isDaemon = true; start() }
                    }
                }
            }.apply { isDaemon = true; start() }
        }

        private fun servir(p: Pair) {
            val entree = p.s.getInputStream()
            if (!poigneeDeMain(entree, p.s.getOutputStream())) return
            val message = java.io.ByteArrayOutputStream()
            while (true) {
                val (tete, charge) = lireTrame(entree) ?: return
                val fin = tete and 0x80 != 0
                when (tete and 0x0F) {
                    8 -> { synchronized(p) { p.s.getOutputStream().write(byteArrayOf(0x88.toByte(), 0)) }; return }

                    9 -> synchronized(p) { p.s.getOutputStream().write(byteArrayOf(0x8A.toByte(), 0)) }

                    0, 1 -> {
                        message.write(charge)
                        if (fin) {
                            recevoir(p, Json.parseToJsonElement(message.toByteArray().decodeToString()).jsonObject)
                            message.reset()
                        }
                    }
                }
            }
        }

        private fun recevoir(p: Pair, m: JsonObject) {
            val ih = m["info_hash"] ?: return
            p.infoHash = ih
            m["peer_id"]?.let { p.peerId = it }
            val reponse = m["answer"]
            if (reponse != null) {
                val cible = pairs.firstOrNull { it.peerId == m["to_peer_id"] } ?: return
                reponses++
                cible.envoyer(buildJsonObject {
                    put("action", JsonPrimitive("announce")); put("answer", reponse)
                    put("offer_id", m["offer_id"]!!); put("peer_id", p.peerId!!); put("info_hash", ih)
                })
                return
            }
            val autres = pairs.filter { it !== p && it.infoHash == ih && it.peerId != null }
            p.envoyer(buildJsonObject {
                put("action", JsonPrimitive("announce")); put("interval", JsonPrimitive(120)); put("info_hash", ih)
                put("complete", JsonPrimitive(0)); put("incomplete", JsonPrimitive(autres.size + 1))
            })
            val lesOffres = m["offers"]?.jsonArray ?: return
            offresRecues += lesOffres.size
            autres.zip(lesOffres).forEach { (autre, o) ->
                offres++
                autre.envoyer(buildJsonObject {
                    put("action", JsonPrimitive("announce")); put("offer", o.jsonObject["offer"]!!)
                    put("offer_id", o.jsonObject["offer_id"]!!); put("peer_id", p.peerId!!); put("info_hash", ih)
                })
            }
        }

        override fun close() {
            runCatching { serveur.close() }
            pairs.forEach { runCatching { it.s.close() } }
        }

        companion object {
            fun poigneeDeMain(entree: InputStream, sortie: OutputStream): Boolean {
                var cle = ""
                while (true) {
                    val ligne = lireLigne(entree) ?: return false
                    if (ligne.isEmpty()) break
                    if (ligne.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) cle = ligne.substringAfter(':').trim()
                }
                val accepte = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((cle + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.ISO_8859_1)))
                val texte = listOf("HTTP/1.1 101 Switching Protocols", "Upgrade: websocket", "Connection: Upgrade",
                    "Sec-WebSocket-Accept: $accepte", "", "",
                ).joinToString("\r\n")
                sortie.write(texte.toByteArray(Charsets.ISO_8859_1))
                sortie.flush()
                return true
            }

            private fun lireLigne(entree: InputStream): String? {
                val b = StringBuilder()
                while (true) {
                    val c = entree.read()
                    if (c < 0) return null
                    if (c == '\n'.code) return b.toString().removeSuffix("\r")
                    b.append(c.toChar())
                }
            }

            private fun lireOctets(entree: InputStream, n: Int): ByteArray? {
                val b = ByteArray(n)
                var lu = 0
                while (lu < n) {
                    val k = entree.read(b, lu, n - lu)
                    if (k < 0) return null
                    lu += k
                }
                return b
            }

            /** Trame client (masquée, RFC 6455) : premier octet (FIN, code d'opération) et charge
             *  démasquée. Une annonce longue arrive en plusieurs trames (continuations). */
            fun lireTrame(entree: InputStream): kotlin.Pair<Int, ByteArray>? {
                val tete = lireOctets(entree, 2) ?: return null
                val premier = tete[0].toInt() and 0xFF
                val masque = tete[1].toInt() and 0x80 != 0
                var n = (tete[1].toInt() and 0x7F).toLong()
                if (n == 126L) n = lireOctets(entree, 2)!!.fold(0L) { a, x -> (a shl 8) or (x.toLong() and 0xFF) }
                else if (n == 127L) n = lireOctets(entree, 8)!!.fold(0L) { a, x -> (a shl 8) or (x.toLong() and 0xFF) }
                val cle = if (masque) lireOctets(entree, 4) ?: return null else null
                val charge = lireOctets(entree, n.toInt()) ?: return null
                if (cle != null) for (i in charge.indices) charge[i] = (charge[i].toInt() xor cle[i % 4].toInt()).toByte()
                return premier to charge
            }

            /** Trame serveur (non masquée), texte. */
            fun ecrireTrame(sortie: OutputStream, charge: ByteArray) {
                val tete = when {
                    charge.size < 126 -> byteArrayOf(0x81.toByte(), charge.size.toByte())

                    charge.size < 65536 -> byteArrayOf(0x81.toByte(), 126, (charge.size shr 8).toByte(), charge.size.toByte())

                    else -> byteArrayOf(
                        0x81.toByte(), 127, 0, 0, 0, 0,
                        (charge.size shr 24).toByte(), (charge.size shr 16).toByte(), (charge.size shr 8).toByte(), charge.size.toByte(),
                    )
                }
                sortie.write(tete + charge)
                sortie.flush()
            }
        }
    }
}
