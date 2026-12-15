package fr.lillite.partage.bittorrent.interop

import fr.lillite.partage.bittorrent.interop.Outils.docker
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID

/**
 * A real BitTorrent client in a Docker container (host network, 127.0.0.1 only). One instance per
 * scenario: started with its own folders, so scenarios never share state. Content placed in
 * [reception] before [ajouter] is checked then seeded; otherwise the client downloads it there.
 */
abstract class ClientExterne(val travail: File, val image: String) : AutoCloseable {
    abstract val nom: String

    /** Lower-case key used by INTEROP_CLIENTS and in the result files. */
    abstract val cle: String

    open val utp = true

    /** BEP 52 v2-only torrents. */
    open val v2Seul = false

    /** MSE/PE can be required on the client side too. */
    open val chiffrementObligatoire = true

    /** The client can start from a magnet link (scenario: they download from us by magnet). */
    open val magnet = true

    /** Experimental client: a failure to start is « not run », never a failed cell. */
    open val experimental = false

    val reception = File(travail, "dl").apply { mkdirs() }
    val torrents = File(travail, "t").apply { mkdirs() }
    val journaux = mutableListOf<String>()
    protected val conteneurs = mutableListOf<String>()
    val port = fr.lillite.partage.bittorrent.TestPorts.free()

    abstract fun demarrer(chiffrementExige: Boolean)
    abstract fun version(): String
    abstract fun ajouter(torrent: File)
    open fun ajouterMagnet(lien: String): Unit = throw UnsupportedOperationException("magnet")

    protected fun nouveauNom() = "interop-$cle-${UUID.randomUUID().toString().take(8)}"

    /** Container logs (last lines), for the failure message. */
    fun dernieresLignes(n: Int = 25): String {
        val conteneur = conteneurs.joinToString("\n") { c -> docker("logs", "--tail", n.toString(), c, delaiS = 30).second.trim() }
        // Clients that write their own log file in the work folder (rTorrent).
        val fichiers = travail.listFiles { f -> f.isFile && f.name.endsWith(".log") }.orEmpty()
            .joinToString("\n") { f -> "== ${f.name}\n" + f.readLines().takeLast(n).joinToString("\n") }
        return (conteneur + "\n" + fichiers).trim().takeLast(4000)
    }

    override fun close() {
        conteneurs.forEach { c ->
            journaux += "== $c\n" + docker("logs", "--tail", "400", c, delaiS = 30).second
            docker("rm", "-f", c, delaiS = 60)
        }
        conteneurs.clear()
    }

    protected fun lancerConteneur(nom: String, vararg args: String): String {
        // Noté avant le lancement : un « docker run » coupé par le délai peut avoir créé le
        // conteneur quand même, et close() doit le supprimer (rm -f d'un absent est sans effet).
        conteneurs += nom
        val (code, sortie) = docker("run", "-d", "--name", nom, "--network", "host", *args, delaiS = 300)
        check(code == 0) { "docker run a échoué : ${sortie.takeLast(800)}" }
        return nom
    }

    /**
     * Short command in a throwaway container (version…): named, and removed in any case, so that a
     * time-out (which only kills the docker client) never leaves it running.
     */
    protected fun dansImage(vararg args: String): String {
        val nom = nouveauNom()
        return try {
            docker("run", "--rm", "--name", nom, *args, delaiS = 60).second
        } finally {
            docker("rm", "-f", nom, delaiS = 30)
        }
    }

    protected fun copierTorrent(torrent: File): File = File(torrents, torrent.name).also { torrent.copyTo(it, true) }
}

/** qBittorrent (libtorrent-rasterbar), official image, driven by its Web API v2. */
class Qbittorrent(travail: File, image: String) : ClientExterne(travail, image) {
    override val nom = "qBittorrent"
    override val cle = "qbittorrent"
    override val v2Seul = true
    private val webPort = fr.lillite.partage.bittorrent.TestPorts.free()
    private var cookie = ""
    private val base get() = "http://127.0.0.1:$webPort/api/v2"

    override fun demarrer(chiffrementExige: Boolean) {
        val config = File(travail, "config").apply { mkdirs() }
        val c = lancerConteneur(nouveauNom(), "-e", "QBT_LEGAL_NOTICE=confirm", "-e", "QBT_WEBUI_PORT=$webPort",
            "-e", "QBT_TORRENTING_PORT=$port", "-e", "PUID=${Outils.uid()}", "-e", "PGID=${Outils.gid()}", "-e", "TZ=UTC",
            "-v", "${config.absolutePath}:/config", "-v", "${reception.absolutePath}:/downloads", "-v", "${torrents.absolutePath}:/t", image,
        )
        // Since 4.6.1 the WebUI has a random password printed once in the log.
        var motDePasse = ""
        Outils.attendre(120, "mot de passe temporaire de qBittorrent") {
            motDePasse = Regex("temporary password is provided for this session: (\\S+)").find(docker("logs", c, delaiS = 30).second)?.groupValues?.get(1).orEmpty()
            motDePasse.isNotEmpty()
        }
        Outils.attendre(60, "connexion à l'API de qBittorrent") {
            val r = Outils.requete("POST", "$base/auth/login", "username=admin&password=$motDePasse".toByteArray(),
                mapOf("Content-Type" to "application/x-www-form-urlencoded", "Referer" to "http://127.0.0.1:$webPort"),
            )
            // 5.x answers 204 and names the cookie per port (QBT_SID_<port>); older ones 200 and « SID ».
            cookie = r.headers().allValues("set-cookie").firstOrNull { "SID" in it.substringBefore('=') }?.substringBefore(';').orEmpty()
            check(r.statusCode() in 200..299 && cookie.isNotEmpty()) {
                "HTTP ${r.statusCode()} « ${r.body().take(200)} », cookies ${r.headers().allValues("set-cookie").map { it.substringBefore('=') }}"
            }
            true
        }
        val prefs = """{"listen_port":$port,"random_port":false,"upnp":false,"dht":false,"pex":false,"lsd":false,
            "encryption":${if (chiffrementExige) 1 else 0},"bittorrent_protocol":0,"anonymous_mode":false,
            "save_path":"/downloads","temp_path_enabled":false,"queueing_enabled":false,"add_trackers_enabled":false,
            "announce_to_all_trackers":true,"announce_to_all_tiers":true,"max_ratio_enabled":false,"max_seeding_time_enabled":false,
            "dl_limit":0,"up_limit":0,"limit_lan_peers":false,"torrent_content_layout":"Original"}""".replace(Regex("\\s+"), "")
        val r = poster("app/setPreferences", "json=" + java.net.URLEncoder.encode(prefs, Charsets.UTF_8))
        check(r.statusCode() == 200) { "setPreferences : ${r.statusCode()} ${r.body()}" }
    }

    private fun poster(chemin: String, corps: String) = Outils.requete(
        "POST", "$base/$chemin", corps.toByteArray(),
        mapOf("Content-Type" to "application/x-www-form-urlencoded", "Cookie" to cookie, "Referer" to "http://127.0.0.1:$webPort"),
    )

    override fun version(): String {
        val v = Outils.requete("GET", "$base/app/version", entetes = mapOf("Cookie" to cookie)).body().trim().removePrefix("v")
        val lt = Regex(""""libtorrent"\s*:\s*"([^"]+)"""").find(Outils.requete("GET", "$base/app/buildInfo", entetes = mapOf("Cookie" to cookie)).body())?.groupValues?.get(1)
        return if (lt != null) "$v (libtorrent $lt)" else v
    }

    override fun ajouter(torrent: File) = ajouterMultipart("torrents", torrent.name, torrent.readBytes())

    override fun ajouterMagnet(lien: String) = ajouterMultipart("urls", null, lien.toByteArray())

    private fun ajouterMultipart(champ: String, fichier: String?, donnees: ByteArray) {
        val limite = "----partage" + UUID.randomUUID().toString().replace("-", "")
        val o = ByteArrayOutputStream()
        fun partie(nom: String, valeur: ByteArray, nomFichier: String? = null) {
            val fichierEnTete = if (nomFichier != null) """; filename="$nomFichier"""" else ""
            o.write(("--$limite\r\n" + """Content-Disposition: form-data; name="$nom"""" + fichierEnTete + "\r\n").toByteArray())
            if (nomFichier != null) o.write("Content-Type: application/x-bittorrent\r\n".toByteArray())
            o.write("\r\n".toByteArray()); o.write(valeur); o.write("\r\n".toByteArray())
        }
        partie(champ, donnees, fichier)
        partie("savepath", "/downloads".toByteArray())
        partie("paused", "false".toByteArray())
        partie("stopped", "false".toByteArray())
        partie("contentLayout", "Original".toByteArray())
        o.write("--$limite--\r\n".toByteArray())
        val r = Outils.requete(
            "POST", "$base/torrents/add", o.toByteArray(),
            mapOf("Content-Type" to "multipart/form-data; boundary=$limite", "Cookie" to cookie, "Referer" to "http://127.0.0.1:$webPort"),
        )
        // 5.x answers JSON (success_count), older versions « Ok. » / « Fails. »
        check(r.statusCode() == 200 && r.body().trim() != "Fails." && !r.body().contains("\"success_count\":0")) { "torrents/add : ${r.statusCode()} ${r.body()}" }
    }
}

/** Transmission (libtransmission), linuxserver image, driven by its RPC. */
class Transmission(travail: File, image: String) : ClientExterne(travail, image) {
    override val nom = "Transmission"
    override val cle = "transmission"
    private val rpcPort = fr.lillite.partage.bittorrent.TestPorts.free()
    private var session = ""

    override fun demarrer(chiffrementExige: Boolean) {
        val config = File(travail, "config").apply { mkdirs() }
        File(config, "settings.json").writeText("""{"rpc-port":$rpcPort,"rpc-bind-address":"127.0.0.1","rpc-whitelist-enabled":false,
            "rpc-host-whitelist-enabled":false,"rpc-authentication-required":false,"peer-port":$port,"peer-port-random-on-start":false,
            "port-forwarding-enabled":false,"dht-enabled":false,"pex-enabled":false,"lpd-enabled":false,"utp-enabled":true,
            "encryption":${if (chiffrementExige) 2 else 1},"download-dir":"/downloads","incomplete-dir-enabled":false,
            "start-added-torrents":true,"ratio-limit-enabled":false,"idle-seeding-limit-enabled":false,
            "speed-limit-down-enabled":false,"speed-limit-up-enabled":false,"alt-speed-enabled":false,"watch-dir-enabled":false}""")
        lancerConteneur(nouveauNom(), "-e", "PUID=${Outils.uid()}", "-e", "PGID=${Outils.gid()}", "-e", "TZ=UTC", "-e", "PEERPORT=$port",
            "-v", "${config.absolutePath}:/config", "-v", "${reception.absolutePath}:/downloads", image,
        )
        Outils.attendre(120, "RPC de Transmission") { rpc("session-get", "{}").contains("\"success\"") }
        // The image's start script may rewrite some keys: set them again at run time.
        val r = rpc("session-set", """{"peer-port":$port,"peer-port-random-on-start":false,"dht-enabled":false,"pex-enabled":false,
            "lpd-enabled":false,"utp-enabled":true,"encryption":"${if (chiffrementExige) "required" else "preferred"}","download-dir":"/downloads",
            "incomplete-dir-enabled":false,"port-forwarding-enabled":false,"seedRatioLimited":false,"idle-seeding-limit-enabled":false}""")
        check(r.contains(""""result":"success"""") || r.contains(""""result": "success"""")) { "session-set : $r" }
    }

    fun rpc(methode: String, arguments: String): String {
        val corps = """{"method":"$methode","arguments":$arguments}""".toByteArray()
        repeat(3) {
            val r = Outils.requete("POST", "http://127.0.0.1:$rpcPort/transmission/rpc", corps,
                mapOf("X-Transmission-Session-Id" to session, "Content-Type" to "application/json"),
            )
            if (r.statusCode() == 409) { session = r.headers().firstValue("X-Transmission-Session-Id").orElse(""); return@repeat }
            return r.body()
        }
        error("RPC de Transmission : jeton de session refusé")
    }

    override fun version(): String = Regex(""""version"\s*:\s*"([^"]+)"""").find(rpc("session-get", """{"fields":["version"]}"""))?.groupValues?.get(1) ?: "?"

    override fun ajouter(torrent: File) {
        val b64 = Base64.getEncoder().encodeToString(torrent.readBytes())
        val r = rpc("torrent-add", """{"metainfo":"$b64","download-dir":"/downloads","paused":false}""")
        check(r.contains("success")) { "torrent-add : $r" }
    }

    override fun ajouterMagnet(lien: String) {
        val r = rpc("torrent-add", """{"filename":"${lien.replace("\"", "%22")}","download-dir":"/downloads","paused":false}""")
        check(r.contains("success")) { "torrent-add (magnet) : $r" }
    }
}

/** rTorrent (libtorrent of rakshasa), Debian testing package, daemon mode with a watched folder. */
class Rtorrent(travail: File, image: String) : ClientExterne(travail, image) {
    override val nom = "rTorrent"
    override val cle = "rtorrent"
    override val utp = false
    override val magnet = false
    private val surveille = File(travail, "watch").apply { mkdirs() }

    override fun demarrer(chiffrementExige: Boolean) {
        File(travail, "session").mkdirs()
        val chiffrement = if (chiffrementExige) "require,require_RC4,allow_incoming,try_outgoing" else "allow_incoming,try_outgoing,enable_retry"
        File(travail, "rtorrent.rc").writeText("""
            directory.default.set = /w/dl
            session.path.set = /w/session
            network.port_range.set = $port-$port
            network.port_random.set = no
            dht.mode.set = disable
            protocol.pex.set = no
            trackers.use_udp.set = no
            protocol.encryption.set = $chiffrement
            pieces.hash.on_completion.set = no
            system.daemon.set = true
            log.open_file = "journal", /w/rtorrent.log
            log.add_output = "info", "journal"
            # « schedule2 » is only a deprecated alias of « schedule » (needs -D on recent versions).
            schedule = watch_directory, 1, 1, ((load.start, (cat, "/w/watch/*.torrent")))
        """.trimIndent() + "\n")
        lancerConteneur(nouveauNom(), "--user", "${Outils.uid()}:${Outils.gid()}", "-e", "HOME=/w", "-e", "TERM=dumb",
            "-v", "${travail.absolutePath}:/w", image, "rtorrent", "-n", "-o", "import=/w/rtorrent.rc",
        )
        Thread.sleep(2000)
    }

    override fun version(): String = dansImage("--entrypoint", "dpkg-query", image, "-W", "-f", "\${Version}", "rtorrent").trim()

    override fun ajouter(torrent: File) { torrent.copyTo(File(surveille, torrent.name), true) }
}

/** aria2: one container per torrent, command line only. */
class Aria2(travail: File, image: String) : ClientExterne(travail, image) {
    override val nom = "aria2"
    override val cle = "aria2"
    override val utp = false
    private var options = listOf<String>()

    override fun demarrer(chiffrementExige: Boolean) {
        options = listOf("--dir=/w/dl", "--listen-port=$port", "--enable-dht=false", "--enable-dht6=false", "--bt-enable-lpd=false",
            "--enable-peer-exchange=false", "--seed-ratio=0.0", "--check-integrity=true", "--bt-hash-check-seed=true",
            "--file-allocation=none", "--summary-interval=0", "--console-log-level=notice", "--bt-stop-timeout=0",
            "--follow-torrent=mem", "--allow-overwrite=true", "--auto-file-renaming=false",
        ) +
            (if (chiffrementExige) listOf("--bt-require-crypto=true", "--bt-min-crypto-level=arc4") else emptyList())
    }

    override fun version(): String = dansImage(image, "aria2c", "--version").lineSequence().firstOrNull()?.removePrefix("aria2 version ")?.trim() ?: "?"

    override fun ajouter(torrent: File) {
        val t = copierTorrent(torrent)
        lancerConteneur(nouveauNom(), "--user", "${Outils.uid()}:${Outils.gid()}", "-v", "${travail.absolutePath}:/w", image, "aria2c", *options.toTypedArray(), "/w/t/${t.name}")
    }

    override fun ajouterMagnet(lien: String) {
        lancerConteneur(nouveauNom(), "--user", "${Outils.uid()}:${Outils.gid()}", "-v", "${travail.absolutePath}:/w", image, "aria2c", *options.toTypedArray(), lien)
    }
}

/** WebTorrent (JavaScript engine), webtorrent-cli under Node. No MSE/PE encryption, no v2. */
class WebTorrent(travail: File, image: String) : ClientExterne(travail, image) {
    override val nom = "WebTorrent"
    override val cle = "webtorrent"
    override val chiffrementObligatoire = false

    override fun demarrer(chiffrementExige: Boolean) = Unit

    override fun version(): String = dansImage(image, "webtorrent", "--version").trim().lineSequence().lastOrNull().orEmpty()

    private fun lancer(source: String) {
        val http = fr.lillite.partage.bittorrent.TestPorts.free()
        lancerConteneur(nouveauNom(), "--user", "${Outils.uid()}:${Outils.gid()}", "-e", "HOME=/w", "-v", "${travail.absolutePath}:/w", image,
            "webtorrent", "download", source, "--out", "/w/dl", "--keep-seeding", "--torrent-port", port.toString(), "--port", http.toString(), "--quiet",
        )
    }

    override fun ajouter(torrent: File) = lancer("/w/t/${copierTorrent(torrent).name}")
    override fun ajouterMagnet(lien: String) = lancer(lien)
}

/**
 * BiglyBT (Java engine from Vuze/Azureus), console interface without a window, commands written on
 * its standard input. Experimental: if it does not start headless, its cells are « not run ».
 */
class BiglyBT(travail: File, image: String) : ClientExterne(travail, image) {
    override val nom = "BiglyBT"
    override val cle = "biglybt"
    override val experimental = true
    override val v2Seul = true
    private var processus: Process? = null
    private val sortie = StringBuffer()

    override fun demarrer(chiffrementExige: Boolean) {
        val nomC = nouveauNom()
        File(travail, "home").mkdirs()
        val p = ProcessBuilder("docker", "run", "-i", "--name", nomC, "--network", "host", "--user", "${Outils.uid()}:${Outils.gid()}",
            "-e", "HOME=/w/home", "-v", "${travail.absolutePath}:/w", image,
        ).redirectErrorStream(true).start()
        conteneurs += nomC
        processus = p
        Thread { p.inputStream.bufferedReader().forEachLine { sortie.append(it).append('\n') } }.apply { isDaemon = true; start() }
        Outils.attendre(240, "invite de la console BiglyBT") { sortie.contains("> ") || sortie.contains("Console") }
        commande("set \"TCP.Listen.Port\" $port int")
        commande("set \"UDP.Listen.Port\" $port int")
        commande("set \"UDP.NonData.Listen.Port\" $port int")
        commande("set \"Plugin.DHT.dht.enabled\" false boolean")
        commande("set \"Plugin.DHT.dht.enabled.v6\" false boolean")
        commande("set \"Peer.Source.Selection.Default.PeerExchange\" false boolean")
        commande("""set "Default save path" "/w/dl" string""")
        commande("set \"Use default data dir\" true boolean")
        commande("set \"network.transport.encrypted.require\" $chiffrementExige boolean")
        // A complete torrent with no known peer stays « queued » (never announced) by default.
        commande("set \"StartStopManager_bAutoStart0Peers\" true boolean")
        commande("""set "network.transport.encrypted.min_level" "RC4" string""")
    }

    private fun commande(c: String) {
        val p = processus ?: error("BiglyBT non démarré")
        p.outputStream.write((c + "\n").toByteArray()); p.outputStream.flush()
        Thread.sleep(500)
    }

    override fun version(): String = Regex("""BiglyBT (\d+(\.\d+)+)""").find(sortie)?.groupValues?.get(1)
        ?: dansImage("--entrypoint", "cat", image, "/opt/biglybt/version.txt").trim()

    override fun ajouter(torrent: File) {
        // The console splits its arguments on spaces (« No files found. Searched for 'Été' »): the .torrent file
        // gets a plain name; the names inside the torrent (accents, spaces) are left untouched.
        val copie = File(torrents, torrent.name.replace(Regex("[^A-Za-z0-9._-]"), "_")).also { torrent.copyTo(it, true) }
        commande("add -o /w/dl /w/t/${copie.name}")
        // Seeding side: start it at once, whatever the queue rules say. The console acts only on the list
        // it showed last (« No torrents in list (Maybe you forgot to 'show torrents' first) »).
        Thread.sleep(2000)
        commande("show torrents")
        commande("forcestart all")
        // Last in the log of a failing cell: whether the uTP module (azutp, put in the image) is loaded and running.
        commande("plugin list")
    }
    override fun ajouterMagnet(lien: String) { commande("add -o /w/dl $lien") }

    override fun close() {
        runCatching { commande("quit") }
        journaux += "== console BiglyBT\n" + sortie.toString().takeLast(20000)
        super.close()
        processus?.destroyForcibly()
    }
}
