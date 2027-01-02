package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Links
import fr.lillite.partage.core.files.deleteTree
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
import org.libtorrent4j.TorrentInfo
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

    /**
     * #110, #114 (correctif 0013) : avec plusieurs connexions par IP (le préréglage de l'appli), les
     * deux sessions s'offrent chacune une connexion WebRTC ; l'une est fermée (même peer id) et
     * son entrée de pair effacée. libtorrent 2.1.3 la cherchait par adresse et port (0 pour un pair
     * WebRTC) et pouvait libérer l'entrée de la connexion restante : écriture après libération à sa
     * fermeture, puis pool de pairs corrompu (SIGSEGV). Le transfert et la fermeture des deux
     * sessions doivent se passer normalement, plusieurs fois de suite.
     */
    @Test fun deuxConnexionsWebRtcEntreLesMemesSessionsSeFermentSansErreur() = repeat(3) {
        scenarioAvecReleve(pendantLeTransfert = true, plusieursParIp = true)
    }

    /**
     * #166 : un torrent hybride (v1 + v2, ce que fait TorrentBuilder) est annoncé sous ses deux
     * empreintes. Les deux bouts d'une connexion WebRTC envoient leur poignée de main en même
     * temps ; chacun doit y mettre l'empreinte de l'essaim où l'autre l'a trouvé. Avant le
     * correctif 0010, le seeder envoyait l'empreinte v1 à un leecher venu d'un magnet à
     * l'empreinte v2 tronquée : « invalid info-hash », la première connexion échouait toujours et
     * seule l'offre suivante, 30 s plus tard (nouvelle annonce du leecher), passait ; en CI,
     * parfois aucune dans le délai. Ici, le fichier (4 Mo, en local) doit arriver bien avant cette
     * nouvelle annonce : avec un magnet à l'empreinte v2 tronquée, mesuré 1,0 s avec le correctif et
     * 30,1 s sans. Le cas v1 passait déjà (les deux bouts envoyaient la v1) : il garde que le
     * correctif ne casse pas cet essaim.
     */
    @Test fun unPairWebRtcDUnTorrentHybrideSeConnecteDesLaPremiereOffre() {
        for (empreinte in Empreinte.entries) {
            val (secondes, releve) = scenarioAvecReleve(pendantLeTransfert = false, empreinte = empreinte)
            assertTrue("fichier reçu en WebRTC après %.1f s seulement : la première offre a échoué (magnet à l'empreinte %s, #166)\n%s"
                .format(secondes, empreinte, releve), secondes < 20.0)
        }
    }

    /**
     * #166, seconde cause : le leecher a déjà un fichier du même nom, mais abîmé. Après les
     * métadonnées, libtorrent vérifie ce fichier ; le seeder, qui étouffe encore le leecher
     * (choke), lui envoie pendant ce temps ses pièces « allowed fast », celles qu'on peut demander
     * sans attendre. Arrivées pendant la vérification, elles ne pouvaient pas être demandées, et
     * torrent::files_checked ne les redemandait qu'à un pair qui ne nous étouffe plus : rien ne
     * partait avant que le seeder libère une place (choker « rate based » à une place, réservée
     * au déblocage optimiste : jusqu'à 30 s). Le correctif 0011 les demande dès la fin de la
     * vérification. En temps normal (sans fichier), la même course se produit une fois sur sept
     * à huit en local. Le fichier de 64 Mo allonge la vérification pour que les pièces
     * arrivent toujours pendant celle-ci. Les premiers blocs doivent arriver bien avant 30 s (sans le
     * correctif, ils attendent le déblocage optimiste du seeder, compté toutes les 30 s depuis le
     * démarrage de sa session) :
     * mesuré 1,0 s avec le correctif (métadonnées et vérification comprises), 30,0 à 30,1 s sans.
     */
    @Test fun desPiecesAllowedFastRecuesPendantLaVerificationSontDemandeesEnsuite() {
        val (secondes, releve) = scenarioAvecReleve(pendantLeTransfert = true, empreinte = Empreinte.V1, fichierAbime = true)
        println("premiers blocs après %.2f s (fichier abîmé, vérifié en entier)".format(secondes))
        assertTrue("premiers blocs reçus après %.1f s seulement : les pièces « allowed fast » arrivées pendant la vérification n'ont pas été demandées (#166)\n%s"
            .format(secondes, releve), secondes < 10.0)
    }

    /** Empreinte mise dans le magnet du leecher. */
    private enum class Empreinte { V1, V2_TRONQUEE }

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
            root.deleteTree()
        }
    }

    /** Le tracker coupe la connexion du seeder juste après lui avoir relayé une offre : la
     *  réponse WebRTC du seeder est prête après la coupure. libtorrent relançait alors une
     *  connexion WebSocket orpheline (hors de la liste du tracker_manager, jamais fermée à
     *  l'arrêt), dont le ping de maintien et la lecture en attente gardaient le fil réseau
     *  vivant : delete_session ne rendait jamais la main (#112, capture CI du 15 déc. 20:26).
     *
     *  La course n'est pas atteinte à chaque essai : si le seeder répond avant de voir la
     *  coupure, sa réponse part encore par la connexion coupée (dont seule l'émission du tracker
     *  est fermée). Le test enchaîne donc les essais jusqu'à deux essais où la fenêtre est
     *  atteinte (aucune réponse par la connexion coupée), 12 au plus, et échoue s'il n'en voit
     *  aucun. Avec le correctif, la fenêtre est déduite de cette absence (rien d'observable ne
     *  distingue une réponse abandonnée d'une réponse jamais produite) ; sans lui, elle se voit
     *  directement : réponse par une connexion orpheline, et fermeture bloquée. */
    @Test fun uneReponseWebRtcPreteApresLaCoupureDuTrackerNeBloquePasLaFermeture() {
        var fenetres = 0
        var essais = 0
        while (fenetres < 2 && essais < 12) {
            if (essaiCoupure(essais++)) fenetres++
        }
        println("Coupure : fenêtre atteinte $fenetres fois en $essais essais")
        assertTrue("fenêtre de course jamais atteinte en $essais essais : cas #112 non exercé", fenetres > 0)
    }

    /** Un essai ; rend vrai si la fenêtre de course a été atteinte. */
    private fun essaiCoupure(graine: Int): Boolean {
        val tracker = TrackerWebTorrent(couperApresOffre = true)
        val root = Files.createTempDirectory("fermeture-coupure").toFile()
        val seedDir = File(root, "seed/dl").apply { mkdirs() }
        val file = File(seedDir, "f.bin").apply { writeBytes(Random(graine).nextBytes(1024 * 1024)) }
        val torrent = TorrentBuilder().path(file).addTracker(tracker.url, 0).generate().entry().bencode()
        fun reglages() = BtSettings(
            listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false,
            addFallbackTrackers = false, addWebTorrentTrackers = false, harvestTrackers = false,
            webtorrent = true, webtorrentStunServer = "", utpOutgoing = false, utpIncoming = false,
            rawOverrides = mapOf("enable_outgoing_tcp" to "false", "enable_incoming_tcp" to "false"),
        )
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, reglages())
        val leecher = TorrentEngine(File(root, "leech/data"), File(root, "leech/dl"), reglages())
        return try {
            seeder.start(); leecher.start()
            val id = runBlocking { seeder.addTorrentBytes(torrent) }
            waitFor(120) { seeder.transfers.value.any { t -> t.id == id && t.progress >= 1f } }
            assertTrue("le seeder ne s'est pas annoncé", waitFor(60) { tracker.annonces > 0 })
            runBlocking { leecher.add(Links.parse("magnet:?xt=urn:btih:$id&tr=${tracker.url}")!!) }
            assertTrue("aucune offre relayée puis coupée (offres ${tracker.offres})", waitFor(60) { tracker.coupures > 0 })
            // La réponse du seeder est prête moins d'une seconde après l'offre. Sans le correctif
            // 0009, elle partait par une connexion orpheline ouverte après la coupure (vue ici :
            // « réponses après coupure 1 ») et la fermeture restait bloquée plus de 60 s. Avec
            // lui, aucune réponse ne doit arriver : elle n'est transmise que par une connexion
            // déjà suivie et démarrée pour ce tracker, et le seeder n'en rouvre pas avant 120 s
            // (délai de nouvel essai après une erreur), bien au-delà de cette attente de 10 s.
            waitFor(10) { tracker.reponsesApresCoupure > 0 }
            val fenetre = tracker.reponsesConnexionCoupee == 0
            println("Coupure : connexions ${tracker.connexions}, réponses par la connexion coupée " +
                "${tracker.reponsesConnexionCoupee}, réponses après coupure ${tracker.reponsesApresCoupure}")
            assertTrue(
                "réponse WebRTC envoyée par une connexion relancée après sa fermeture (orpheline, #112)",
                tracker.reponsesApresCoupure == 0,
            )
            fermer("seeder dont la connexion a été coupée", seeder)
            fermer("leecher", leecher)
            fenetre
        } finally {
            tracker.close()
            root.deleteTree()
        }
    }

    /** Renvoie le temps, en secondes, mis par le leecher à recevoir ce qu'il attendait. */
    private fun scenario(pendantLeTransfert: Boolean, empreinte: Empreinte = Empreinte.V2_TRONQUEE): Double =
        scenarioAvecReleve(pendantLeTransfert, empreinte).first

    /** [scenario], avec le relevé daté de la signalisation : il dit où une connexion lente a calé (#166). */
    private fun scenarioAvecReleve(
        pendantLeTransfert: Boolean,
        empreinte: Empreinte = Empreinte.V2_TRONQUEE,
        fichierAbime: Boolean = false,
        plusieursParIp: Boolean = false,
    ): kotlin.Pair<Double, String> {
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
            multipleConnectionsPerIp = plusieursParIp,
            rawOverrides = mapOf("enable_outgoing_tcp" to "false", "enable_incoming_tcp" to "false"),
        )
        val seeder = TorrentEngine(File(root, "seed/data"), seedDir, reglages())
        val leechDir = File(root, "leech/dl").apply { mkdirs() }
        // fichier déjà là mais abîmé (autres octets, même taille) : vérifié en entier après les métadonnées
        if (fichierAbime) File(leechDir, "f.bin").outputStream().use { o -> val r = Random(7); repeat(taille) { o.write(r.nextBytes(1024 * 1024)) } }
        val leecher = TorrentEngine(File(root, "leech/data"), leechDir, reglages())
        try {
            seeder.start(); leecher.start()
            val id = runBlocking { seeder.addTorrentBytes(torrent) }
            waitFor(120) { seeder.transfers.value.any { it.id == id && it.progress >= 1f } }
            // l'identifiant du moteur est la meilleure empreinte : la v2 tronquée d'un hybride
            val btih = when (empreinte) {
                Empreinte.V2_TRONQUEE -> id
                Empreinte.V1 -> TorrentInfo.bdecode(torrent).infoHashes().v1.toHex()
            }
            runBlocking { leecher.add(Links.parse("magnet:?xt=urn:btih:$btih&tr=${tracker.url}")!!) }
            // fichier abîmé : les premiers octets suffisent (0,04 % = 2 blocs de 16 Kio ; pièces de 128 Kio)
            val seuil = if (fichierAbime) 0.0004f else if (pendantLeTransfert) 0.05f else 1f
            // un seul torrent chez le leecher : son identifiant suit l'empreinte du magnet
            val debut = System.nanoTime()
            val atteint = waitFor(120) { leecher.transfers.value.any { it.progress >= seuil } }
            val secondes = (System.nanoTime() - debut) / 1_000_000_000.0
            println("WebRTC : offres relayées ${tracker.offres}, réponses relayées ${tracker.reponses}, " +
                "progression ${leecher.transfers.value.firstOrNull()?.progress}")
            // #166 : relevé daté de la signalisation (qui offre à qui, candidats ICE de chaque SDP,
            // délai de la réponse) et pairs vus par le leecher, pour qu'un échec en CI dise où
            // la connexion s'est arrêtée.
            assertTrue(
                "aucun échange WebRTC entre les deux sessions (offres ${tracker.offres}, réponses ${tracker.reponses}, " +
                    "pairs du leecher ${leecher.transfers.value.firstOrNull()?.peers}, " +
                    "seeder = ${tracker.premierPair})\n" + tracker.releve(),
                atteint,
            )
            val releve = "pairs du leecher ${leecher.transfers.value.firstOrNull()?.peers}, seeder = ${tracker.premierPair}\n" + tracker.releve()
            fermer("seeder", seeder)
            fermer("leecher", leecher)
            return secondes to releve
        } finally {
            tracker.close()
            root.deleteTree()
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
    internal class TrackerWebTorrent(private val couperApresOffre: Boolean = false) : AutoCloseable {
        private val serveur = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val url = "ws://127.0.0.1:${serveur.localPort}/announce"
        private val pairs = CopyOnWriteArrayList<Pair>()

        @Volatile var offres = 0

        @Volatile var reponses = 0

        @Volatile var offresRecues = 0

        /** Offres reçues sans aucun candidat « host » : le pair qui les recevrait ne pourrait pas nous joindre. */
        @Volatile var offresSansAdresse = 0

        @Volatile var annonces = 0

        @Volatile var connexions = 0

        @Volatile var coupures = 0

        @Volatile var reponsesApresCoupure = 0

        @Volatile var reponsesConnexionCoupee = 0

        @Volatile private var coupee: Pair? = null

        private val debut = System.nanoTime()
        private val evenements = CopyOnWriteArrayList<String>()

        /** Pair qui a annoncé en premier : le seeder dans [scenario], qui démarre avant le leecher. */
        @Volatile var premierPair: String? = null

        private fun nom(p: Pair) = p.peerId?.jsonPrimitive?.content?.let { "pair-" + it.hashCode().toUInt().toString(16) } ?: "?"

        private fun noter(texte: String) {
            if (evenements.size < 60) evenements += "%7.2f s  %s".format((System.nanoTime() - debut) / 1e9, texte)
        }

        /** Adresses et types des candidats ICE d'une SDP (lignes « a=candidate »). */
        private fun candidats(sdp: JsonElement?): String {
            val texte = runCatching { sdp?.jsonObject?.get("sdp")?.jsonPrimitive?.content }.getOrNull() ?: return "SDP illisible"
            val liste = texte.lineSequence().filter { it.startsWith("a=candidate") }.map { l ->
                val c = l.trim().split(' ')
                "${c.getOrNull(2)} ${c.getOrNull(4)}:${c.getOrNull(5)} ${c.getOrNull(7)}"
            }.toList()
            return if (liste.isEmpty()) "aucun candidat" else liste.joinToString(", ")
        }

        /** Adresses des candidats « host » de toutes les offres reçues. */
        val adressesOffertes: MutableSet<String> = java.util.concurrent.CopyOnWriteArraySet()

        private fun adresses(offre: JsonElement?): List<String> {
            val sdp = runCatching { offre?.jsonObject?.get("sdp")?.jsonPrimitive?.content }.getOrNull().orEmpty()
            return sdp.lineSequence().map { it.trim().split(' ') }.filter { it.first().startsWith("a=candidate") && it.getOrNull(7) == "host" }.map { it[4] }.toList()
        }

        fun releve(): String = "Signalisation (#166) :\n" + evenements.joinToString("\n")

        private class Pair(val s: Socket, val apresCoupure: Boolean) {
            /** Empreintes annoncées sur cette connexion : un torrent hybride annonce les deux. */
            val infoHashes: MutableSet<JsonElement> = java.util.concurrent.CopyOnWriteArraySet()

            @Volatile var peerId: JsonElement? = null

            fun envoyer(o: JsonObject) = synchronized(this) { ecrireTrame(s.getOutputStream(), o.toString().toByteArray()) }
        }

        init {
            Thread {
                runCatching {
                    while (true) {
                        val p = Pair(serveur.accept(), coupures > 0)
                        connexions++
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

        /** [offresRecues] en dernier : qui attend une offre trouve ses adresses déjà lues (#417). */
        private fun compter(adressesDesOffres: List<List<String>>) {
            offresSansAdresse += adressesDesOffres.count { it.isEmpty() }
            adressesDesOffres.forEach { adressesOffertes += it }
            offresRecues += adressesDesOffres.size
        }

        private fun recevoir(p: Pair, m: JsonObject) {
            val ih = m["info_hash"] ?: return
            p.infoHashes += ih
            m["peer_id"]?.let { p.peerId = it }
            val reponse = m["answer"]
            if (reponse != null) {
                relayerReponse(p, m, ih, reponse)
                return
            }
            annonces++
            if (premierPair == null) premierPair = nom(p)
            noter("annonce de ${nom(p)} (${m["offers"]?.jsonArray?.size ?: 0} offres)")
            val autres = pairs.filter { it !== p && ih in it.infoHashes && it.peerId != null }
            p.envoyer(buildJsonObject {
                put("action", JsonPrimitive("announce")); put("interval", JsonPrimitive(120)); put("info_hash", ih)
                put("complete", JsonPrimitive(0)); put("incomplete", JsonPrimitive(autres.size + 1))
            })
            val lesOffres = m["offers"]?.jsonArray ?: return
            compter(lesOffres.map { adresses(it.jsonObject["offer"]) })
            autres.zip(lesOffres).forEach { (autre, o) ->
                offres++
                noter("offre ${nom(p)} → ${nom(autre)} [${candidats(o.jsonObject["offer"])}]")
                // marquée avant l'envoi : une réponse arrivée juste après compte bien pour elle
                val couper = couperApresOffre && coupures == 0
                if (couper) {
                    coupee = autre
                    coupures++
                }
                autre.envoyer(buildJsonObject {
                    put("action", JsonPrimitive("announce")); put("offer", o.jsonObject["offer"]!!)
                    put("offer_id", o.jsonObject["offer_id"]!!); put("peer_id", p.peerId!!); put("info_hash", ih)
                })
                if (couper) {
                    // fin d'émission (FIN) plutôt que close() : un close() avec des données
                    // reçues non lues enverrait RST et pourrait faire perdre l'offre au seeder.
                    // Le seeder lit l'offre, puis la fin de connexion, et ferme de son côté.
                    synchronized(autre) { runCatching { autre.s.shutdownOutput() } }
                }
            }
        }

        private fun relayerReponse(p: Pair, m: JsonObject, ih: JsonElement, reponse: JsonElement) {
            val cible = pairs.firstOrNull { it.peerId == m["to_peer_id"] }
            if (cible == null) {
                noter("réponse de ${nom(p)} sans destinataire connecté")
                return
            }
            reponses++
            noter("réponse ${nom(p)} → ${nom(cible)} [${candidats(reponse)}]")
            if (p.apresCoupure) reponsesApresCoupure++
            if (p === coupee) reponsesConnexionCoupee++
            cible.envoyer(buildJsonObject {
                put("action", JsonPrimitive("announce")); put("answer", reponse)
                put("offer_id", m["offer_id"]!!); put("peer_id", p.peerId!!); put("info_hash", ih)
            })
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
