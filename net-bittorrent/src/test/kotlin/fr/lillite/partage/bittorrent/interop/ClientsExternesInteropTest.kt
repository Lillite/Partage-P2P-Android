package fr.lillite.partage.bittorrent.interop

import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.Encryption
import fr.lillite.partage.bittorrent.TestPorts
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.core.Links
import fr.lillite.partage.core.TransferState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.libtorrent4j.TorrentBuilder
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/**
 * Partage P2P against real BitTorrent clients (cahier IO-2 to IO-6): qBittorrent, Transmission,
 * rTorrent, aria2, WebTorrent and BiglyBT, each in a Docker container on this machine. Peers meet
 * through [MiniTracker] only. Every cell (client × scenario) is run even if another fails, writes its
 * result as JSON for the public dashboard (tableaux.py) and the test fails at the end if any cell
 * failed. Skipped without INTEROP_CLIENTS (« tous » or a comma-separated list of keys).
 *
 * Scenarios: S1 they send / we receive; S2 we send / they receive; S3 magnet: metadata from them
 * (BEP 9); S3b they fetch a magnet from us; S4 MSE/PE required; S5 uTP only (BEP 29); S6 hybrid
 * v1+v2 torrent and S6b v2-only (BEP 52); S7 several files, folders, empty file, accented names.
 * Throughput is recorded on S1 and S2.
 */
class ClientsExternesInteropTest {
    private val demandes = System.getenv("INTEROP_CLIENTS").orEmpty().lowercase()
    private val sortie = File(System.getenv("INTEROP_RESULTATS") ?: File(System.getProperty("java.io.tmpdir"), "interop-resultats").path)
    private val journaux = File(System.getenv("INTEROP_JOURNAUX") ?: File(sortie, "journaux").path)
    private val tailleMo = (System.getenv("INTEROP_TAILLE_MO") ?: "16").toInt()

    private fun image(cle: String, defaut: String) = System.getenv("INTEROP_IMAGE_${cle.uppercase()}") ?: defaut

    private val fabriques: Map<String, (File) -> ClientExterne> = linkedMapOf(
        "qbittorrent" to { d -> Qbittorrent(d, image("qbittorrent", "qbittorrentofficial/qbittorrent-nox:latest")) },
        "transmission" to { d -> Transmission(d, image("transmission", "lscr.io/linuxserver/transmission:latest")) },
        "rtorrent" to { d -> Rtorrent(d, image("rtorrent", "partage-interop/rtorrent:latest")) },
        "aria2" to { d -> Aria2(d, image("aria2", "partage-interop/aria2:latest")) },
        "webtorrent" to { d -> WebTorrent(d, image("webtorrent", "partage-interop/webtorrent:latest")) },
        "biglybt" to { d -> BiglyBT(d, image("biglybt", "partage-interop/biglybt:latest")) },
    )

    private data class Scenario(val id: String, val libelle: String)

    private val scenarios = listOf(
        Scenario("S1", "Ils envoient, nous recevons (.torrent v1)"),
        Scenario("S2", "Nous envoyons, ils reçoivent"),
        Scenario("S3", "Lien magnet : métadonnées reçues d'eux (BEP 9)"),
        Scenario("S3b", "Lien magnet : ils reçoivent de nous"),
        Scenario("S4", "Chiffrement MSE/PE obligatoire"),
        Scenario("S5", "uTP seul (BEP 29)"),
        Scenario("S6", "Torrent hybride v1+v2 (BEP 52)"),
        Scenario("S6b", "Torrent v2 seul (BEP 52)"),
        Scenario("S7", "Plusieurs fichiers, dossiers, fichier vide, accents"),
    )

    private class NonApplicable(message: String) : Exception(message)

    @Test fun realClientsExchangeFilesWithUs() {
        assumeTrue("INTEROP_CLIENTS absent : interopérabilité avec les clients externes ignorée", demandes.isNotBlank())
        assumeTrue("Docker absent : clients externes non testés", Outils.dockerDisponible())
        val choisis = if (demandes == "tous" || demandes == "all") fabriques.keys.toList()
        else demandes.split(',').map { it.trim() }.filter { it in fabriques }
        assumeTrue("aucun client connu dans INTEROP_CLIENTS=$demandes", choisis.isNotEmpty())
        sortie.mkdirs(); journaux.mkdirs()
        // Every chosen cell exists from the start as a failure « not run »: if the job is stopped (time
        // limit), the cells it never reached show as failures instead of vanishing from the dashboard.
        // Marked provisional, so a later real pass is not mistaken for a pass on retry.
        for (cle in choisis) {
            // The display name (« qBittorrent ») keys the cell in the history: same as a played cell.
            val essai = Files.createTempDirectory("interop-nom-").toFile()
            val nom = try { fabriques.getValue(cle)(essai).nom } finally { Outils.effacer(essai) }
            for (s in scenarios) {
                if (!File(sortie, "$cle-${s.id}.case.json").isFile) {
                    ecrire(cle, nom, "", s, "echec", "Case non exécutée : le job s'est arrêté avant elle (délai dépassé ?).", 0.0, null, provisoire = true)
                }
            }
        }
        val echecs = mutableListOf<String>()
        for (cle in choisis) {
            var version = ""
            for (s in scenarios) {
                val r = jouerCase(cle, s) { version = it }
                println("Interop ${r.nom} ${s.id} : ${r.statut}${if (r.message.isNotBlank()) " — ${r.message.lineSequence().first()}" else ""}")
                // Whole message (client log included) in the job log: the cell's diagnosis without the artifacts.
                if (r.statut == "echec") r.message.lineSequence().drop(1).take(60).forEach { println("        $it") }
                if (r.statut == "echec") echecs += "${r.nom} ${s.id} : ${r.message.lineSequence().first()}"
                ecrire(cle, r.nom, version, s, r.statut, r.message, r.duree, r.debit)
            }
        }
        assertTrue("Cases en échec :\n" + echecs.joinToString("\n"), echecs.isEmpty())
    }

    private class ClientNonDemarre(message: String, cause: Throwable) : Exception(message, cause)

    private class Case(val nom: String, val statut: String, val message: String, val duree: Double, val debit: Double?)

    /** One cell: a fresh client and a fresh engine, always cleaned up; never throws. */
    private fun jouerCase(cle: String, s: Scenario, versionLue: (String) -> Unit): Case {
        val racine = Files.createTempDirectory("interop-$cle-${s.id}-").toFile()
        val debut = System.nanoTime()
        var client: ClientExterne? = null
        var statut: String
        var message = ""
        var debit: Double? = null
        try {
            client = fabriques.getValue(cle)(File(racine, "client"))
            debit = jouer(s.id, client, racine, versionLue)
            statut = "reussi"
        } catch (e: NonApplicable) {
            statut = "na"
            message = e.message.orEmpty()
        } catch (e: ClientNonDemarre) {
            statut = if (client?.experimental == true) "ignore" else "echec"
            val journal = client?.let { "\n--- journal du client ---\n" + runCatching { it.dernieresLignes() }.getOrDefault("") }
            message = "client non démarré : ${e.message}" + journal.orEmpty()
        } catch (e: Throwable) {
            statut = "echec"
            val journal = client?.let { "\n--- journal du client ---\n" + runCatching { it.dernieresLignes() }.getOrDefault("") }
            message = (e.message ?: e.javaClass.simpleName) + journal.orEmpty()
        } finally {
            client?.let { c ->
                runCatching { c.close() }
                runCatching { File(journaux, "$cle-${s.id}.log").writeText(c.journaux.joinToString("\n")) }
            }
            Outils.effacer(racine)
        }
        return Case(client?.nom ?: cle, statut, message, (System.nanoTime() - debut) / 1e9, debit)
    }

    private fun ecrire(
        cle: String, nom: String, version: String, s: Scenario, statutBrut: String, message: String, duree: Double, debit: Double?,
        provisoire: Boolean = false,
    ) {
        // The test-retry plugin may run this test again: a cell that failed before and passes now is
        // « passed on retry », never a plain pass (the dashboard stays honest, IO-9).
        val fichier = File(sortie, "$cle-${s.id}.case.json")
        val texte = if (fichier.isFile) fichier.readText() else ""
        val avant = if ("\"provisoire\":true" in texte) null else Regex(""""statut":"([a-z_]+)"""").find(texte)?.groupValues?.get(1)
        val statut = if (statutBrut == "reussi" && (avant == "echec" || avant == "reussi_relance")) "reussi_relance" else statutBrut
        fun js(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "").replace("\t", " ")
            .filter { it >= ' ' || it == '\n' } + "\""
        val champs = listOfNotNull(
            """"reseau":"BitTorrent"""", "\"client\":${js(nom)}", "\"version\":${js(version)}", "\"scenario\":${js(s.id)}",
            "\"libelle\":${js(s.libelle)}", "\"statut\":${js(statut)}", "\"message\":${js(message.take(1500))}",
            "\"duree_s\":${"%.1f".format(java.util.Locale.ROOT, duree)}", debit?.let { "\"debit_mo_s\":${"%.2f".format(java.util.Locale.ROOT, it)}" },
            if (provisoire) "\"provisoire\":true" else null,
        )
        fichier.writeText("{" + champs.joinToString(",") + "}\n")
    }

    private fun reglages(chiffrement: Boolean = false, utpSeul: Boolean = false) = BtSettings(
        listenPort = TestPorts.free(), dht = false, lsd = false, upnp = false, natpmp = false, addFallbackTrackers = false, pex = false,
        encryption = if (chiffrement) Encryption.REQUIRED else Encryption.PREFERRED,
        tcpIncoming = !utpSeul, tcpOutgoing = !utpSeul,
    )

    private class Contenu(val chemin: File, val torrent: File, val infoHashV1: String?, val infoHashV2: String?, val octets: Long)

    /** A random file (or the S7 folder) with its .torrent announcing to [tracker]. */
    private fun creer(dans: File, nom: String, tracker: MiniTracker, sorte: String = "v1"): Contenu {
        dans.mkdirs()
        val rnd = Random(nom.hashCode())
        val chemin = if (sorte == "dossier") File(dans, "Été à la mer").also { d ->
            File(d, "a/b").mkdirs()
            File(d, "a/b/vidéo.bin").writeBytes(rnd.nextBytes(3 * 1024 * 1024 + 17))
            File(d, "œuvre ñ.bin").writeBytes(rnd.nextBytes(1024 * 1024 + 5))
            File(d, "lisez-moi.txt").writeText("Partage P2P — essai d'interopérabilité\n")
            File(d, "vide.txt").writeBytes(ByteArray(0))
        } else File(dans, nom).also { f -> f.outputStream().use { o -> repeat(tailleMo) { o.write(rnd.nextBytes(1024 * 1024)) } } }
        val flags = when (sorte) {
            "v2" -> TorrentBuilder.V2_ONLY
            "hybride" -> org.libtorrent4j.swig.create_flags_t()
            else -> TorrentBuilder.V1_ONLY
        }
        val octets = TorrentBuilder().path(chemin).flags(flags).addTracker(tracker.url, 0).generate().entry().bencode()
        val ti = TorrentInfo(octets)
        val h = ti.swig().info_hashes()
        val torrent = File(dans.parentFile, "${chemin.name}.torrent").apply { writeBytes(octets) }
        val taille = if (chemin.isFile) chemin.length() else chemin.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return Contenu(chemin, torrent, if (h.has_v1()) h.getV1().to_hex() else null, if (h.has_v2()) h.getV2().to_hex() else null, taille)
    }

    /** Copies [src] (file or folder) into [dest] (a folder). Our own files: no links to follow. */
    private fun copier(src: File, dest: File) {
        if (src.isFile) src.copyTo(File(dest, src.name), true) else src.copyRecursively(File(dest, src.name), true)
    }

    private fun cleTracker(c: Contenu) = (c.infoHashV1 ?: c.infoHashV2!!.take(40))

    private fun identiques(attendu: File, recu: File): Boolean =
        recu.exists() && Outils.contenu(attendu) == Outils.contenu(recu)

    /** A scenario the client cannot play is « not applicable », never « passed ». */
    private fun verifierApplicable(id: String, client: ClientExterne) {
        val raison = when {
            id == "S4" && !client.chiffrementObligatoire -> "ne gère pas le chiffrement MSE/PE"
            id == "S5" && !client.utp -> "ne gère pas uTP"
            id == "S6b" && !client.v2Seul -> "ne gère pas les torrents v2 seuls"
            id == "S3b" && !client.magnet -> "ne s'ouvre pas sur un lien magnet sans interface"
            else -> null
        }
        if (raison != null) throw NonApplicable("${client.nom} $raison")
    }

    private fun demarrerClient(client: ClientExterne, chiffrement: Boolean, versionLue: (String) -> Unit) {
        try {
            client.demarrer(chiffrement)
            val empreinte = client.image.takeIf { it.isNotBlank() }?.let { Outils.empreinteImage(it) }.orEmpty()
            versionLue(runCatching { client.version() }.getOrDefault("?") + if (empreinte.isNotBlank()) " · $empreinte" else "")
        } catch (e: Throwable) {
            throw ClientNonDemarre(e.message ?: e.javaClass.simpleName, e)
        }
    }

    private fun magnet(c: Contenu, tracker: MiniTracker, hash: String) =
        "magnet:?xt=urn:btih:$hash&dn=${c.chemin.name}&tr=${java.net.URLEncoder.encode(tracker.url, Charsets.UTF_8)}"

    /** Plays one scenario; returns the throughput (MB/s) for S1 and S2, else null. */
    private fun jouer(id: String, client: ClientExterne, racine: File, versionLue: (String) -> Unit): Double? = runBlocking {
        verifierApplicable(id, client)
        val chiffrement = id == "S4"
        demarrerClient(client, chiffrement, versionLue)
        MiniTracker().use { tracker ->
            val nous = File(racine, "nous")
            val moteur = TorrentEngine(File(nous, "data"), File(nous, "dl"), reglages(chiffrement = chiffrement, utpSeul = id == "S5"))
            try {
                moteur.start()
                val sorte = when (id) {
                    "S6" -> "hybride"
                    "S6b" -> "v2"
                    "S7" -> "dossier"
                    else -> "v1"
                }
                val c = creer(File(racine, "source/contenu"), "interop-$id.bin", tracker, sorte)
                if (id != "S2" && id != "S3b") ilsEnvoient(id, client, moteur, tracker, c, nous) else nousEnvoyons(id, client, moteur, tracker, c, nous)
            } finally {
                runCatching { moteur.close() }
            }
        }
    }

    /** Their side seeds (content placed in their folder, then the torrent added), we download. */
    private suspend fun ilsEnvoient(id: String, client: ClientExterne, moteur: TorrentEngine, tracker: MiniTracker, c: Contenu, nous: File): Double? {
        copier(c.chemin, client.reception)
        client.ajouter(c.torrent)
        Outils.attendre(240, "${client.nom} annonce le torrent au tracker") { tracker.ports(cleTracker(c)).isNotEmpty() }
        val t0 = System.nanoTime()
        val idMoteur = if (id == "S3") moteur.add(Links.parse(magnet(c, tracker, c.infoHashV1!!))!!) else moteur.addTorrentBytes(c.torrent.readBytes())
        Outils.attendre(300, "réception complète chez nous") { moteur.transfers.value.any { it.id == idMoteur && it.progress >= 1f } }
        val secondes = (System.nanoTime() - t0) / 1e9
        // Every file, byte for byte (empty file and accented names included).
        Outils.attendre(30, "fichiers reçus identiques") { identiques(c.chemin, File(nous, "dl/${c.chemin.name}")) }
        return if (id == "S1") c.octets / 1e6 / secondes else null
    }

    /** We seed, they download (from the .torrent, or from a magnet link for S3b). */
    private suspend fun nousEnvoyons(id: String, client: ClientExterne, moteur: TorrentEngine, tracker: MiniTracker, c: Contenu, nous: File): Double? {
        copier(c.chemin, File(nous, "dl"))
        val idMoteur = moteur.addTorrentBytes(c.torrent.readBytes())
        Outils.attendre(120, "notre partage prêt") { moteur.transfers.value.any { it.id == idMoteur && it.state == TransferState.SEEDING } }
        Outils.attendre(120, "notre annonce au tracker") { tracker.ports(cleTracker(c)).isNotEmpty() }
        val t0 = System.nanoTime()
        if (id == "S3b") client.ajouterMagnet(magnet(c, tracker, c.infoHashV1!!)) else client.ajouter(c.torrent)
        Outils.attendre(300, "réception complète chez ${client.nom}") { identiques(c.chemin, File(client.reception, c.chemin.name)) }
        val secondes = (System.nanoTime() - t0) / 1e9
        return if (id == "S2") c.octets / 1e6 / secondes else null
    }
}
