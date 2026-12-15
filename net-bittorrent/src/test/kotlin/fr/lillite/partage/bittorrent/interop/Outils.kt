package fr.lillite.partage.bittorrent.interop

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Small helpers shared by the external-client interoperability test. */
object Outils {
    /** Runs a command; returns (exit code, stdout+stderr). Never throws on a non-zero exit. */
    fun lancer(vararg cmd: String, delaiS: Long = 300, entree: String? = null): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        if (entree != null) p.outputStream.use { it.write(entree.toByteArray()) } else p.outputStream.close()
        val sortie = ByteArrayOutputStream()
        val lecteur = Thread { p.inputStream.copyTo(sortie) }.apply { isDaemon = true; start() }
        if (!p.waitFor(delaiS, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return -1 to "délai dépassé ($delaiS s) : ${cmd.joinToString(" ")}"
        }
        lecteur.join(5000)
        return p.exitValue() to sortie.toString(Charsets.UTF_8)
    }

    fun docker(vararg args: String, delaiS: Long = 300): Pair<Int, String> = lancer("docker", *args, delaiS = delaiS)

    fun dockerDisponible(): Boolean = runCatching { docker("info", "--format", "{{.ServerVersion}}", delaiS = 30).first == 0 }.getOrDefault(false)

    /** Image reference with its digest, for the dashboard (« image@sha256:… »). */
    fun empreinteImage(image: String): String =
        docker("image", "inspect", "--format", "{{if .RepoDigests}}{{index .RepoDigests 0}}{{else}}{{.Id}}{{end}}", image, delaiS = 30)
            .second.trim().substringAfter("@", "").take(19)

    fun uid(): String = lancer("id", "-u").second.trim()
    fun gid(): String = lancer("id", "-g").second.trim()

    /**
     * Deletes [dir] WITHOUT following symbolic links (lesson of the eMuleAI/Wine incident: a link to
     * "/" inside a container's folder made File.deleteRecursively() erase the machine).
     */
    fun effacer(dir: File) {
        val start = dir.toPath()
        if (!Files.exists(start, LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
            override fun visitFile(f: Path, a: BasicFileAttributes): FileVisitResult {
                runCatching { Files.deleteIfExists(f) }; return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(f: Path, e: java.io.IOException): FileVisitResult {
                runCatching { Files.deleteIfExists(f) }; return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(d: Path, e: java.io.IOException?): FileVisitResult {
                runCatching { Files.deleteIfExists(d) }; return FileVisitResult.CONTINUE
            }
        })
    }

    fun attendre(secondes: Int, quoi: String, condition: () -> Boolean) {
        val fin = System.currentTimeMillis() + secondes * 1000L
        var derniere: Throwable? = null
        while (System.currentTimeMillis() < fin) {
            val r = runCatching(condition)
            if (r.getOrDefault(false)) return
            r.exceptionOrNull()?.let { derniere = it }
            Thread.sleep(500)
        }
        // The last error seen while waiting says why (refused connection, HTTP answer…).
        val pourquoi = derniere?.let { " ; dernière erreur : ${it.javaClass.simpleName} ${it.message.orEmpty().take(300)}" }.orEmpty()
        throw AssertionError("Délai dépassé ($secondes s) : $quoi$pourquoi")
    }

    fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        f.inputStream().use { i ->
            val b = ByteArray(1 shl 16)
            var n = i.read(b)
            while (n >= 0) {
                md.update(b, 0, n)
                n = i.read(b)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Every regular file under [dir], relative path -> sha256 (empty files included). */
    fun contenu(dir: File): Map<String, String> =
        if (dir.isFile) mapOf(dir.name to sha256(dir))
        else dir.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.filter { it.isFile }
            .associate { it.relativeTo(dir).invariantSeparatorsPath to sha256(it) }

    val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    fun requete(methode: String, url: String, corps: ByteArray? = null, entetes: Map<String, String> = emptyMap()): HttpResponse<String> {
        val b = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(30))
        entetes.forEach { (k, v) -> b.header(k, v) }
        b.method(methode, if (corps == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(corps))
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString())
    }
}

/**
 * Minimal HTTP BitTorrent tracker on 127.0.0.1 (BEP 3, compact answers BEP 23). The only way the
 * peers find each other: DHT, PEX and local discovery are off everywhere, so a result never depends
 * on the outside network. Path /announce: libtorrent's SSRF guard only accepts that path on localhost.
 * Peers are given with this machine's own non-loopback IPv4 (INTEROP_IP to choose it): Transmission
 * ignores 127.0.0.1 peers from a tracker (checked with 4.0.5); every client listens on all addresses.
 */
class MiniTracker : AutoCloseable {
    private val serveur = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    /** info-hash (hex, 20 bytes) -> peer port -> last announce. */
    private val pairs = ConcurrentHashMap<String, ConcurrentHashMap<Int, Long>>()
    val url: String get() = "http://127.0.0.1:${serveur.address.port}/announce"
    private val ip: ByteArray = adresseDesPairs().address

    init {
        serveur.createContext("/announce") { ex ->
            val q = parametres(ex.requestURI.rawQuery.orEmpty())
            val hash = q["info_hash"]?.joinToString("") { "%02x".format(it) }
            val port = q["port"]?.toString(Charsets.ISO_8859_1)?.toIntOrNull()
            val evenement = q["event"]?.toString(Charsets.ISO_8859_1)
            val reponse = if (hash == null || port == null) {
                "d14:failure reason16:requete invalidee".toByteArray(Charsets.ISO_8859_1)
            } else {
                val liste = pairs.getOrPut(hash) { ConcurrentHashMap() }
                if (evenement == "stopped") liste.remove(port) else liste[port] = System.currentTimeMillis()
                val autres = liste.keys.filter { it != port }
                val compact = ByteArrayOutputStream()
                autres.forEach { p -> compact.write(ip); compact.write(byteArrayOf((p shr 8).toByte(), p.toByte())) }
                val o = ByteArrayOutputStream()
                o.write("d8:completei${liste.size}e10:incompletei0e8:intervali30e12:min intervali5e5:peers${compact.size()}:".toByteArray())
                o.write(compact.toByteArray())
                o.write("6:peers60:e".toByteArray())
                o.toByteArray()
            }
            ex.responseHeaders.add("Content-Type", "text/plain")
            ex.sendResponseHeaders(200, reponse.size.toLong())
            ex.responseBody.use { it.write(reponse) }
        }
        serveur.start()
    }

    /** Ports that announced [hashHex] (v1 info-hash, or the truncated v2 one). */
    fun ports(hashHex: String): Set<Int> = pairs[hashHex.lowercase()]?.keys?.toSet().orEmpty()

    override fun close() = serveur.stop(0)

    companion object {
        fun adresseDesPairs(): java.net.InetAddress {
            System.getenv("INTEROP_IP")?.takeIf { it.isNotBlank() }?.let { return java.net.InetAddress.getByName(it) }
            val candidates = java.net.NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .sortedBy { if (it.name.startsWith("docker") || it.name.startsWith("br-") || it.name.startsWith("veth")) 1 else 0 }
                .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<java.net.Inet4Address>()
            return candidates.firstOrNull() ?: java.net.InetAddress.getLoopbackAddress()
        }

        /** Query string with raw percent-decoding: info_hash is binary, not UTF-8. */
        fun parametres(brut: String): Map<String, ByteArray> = brut.split('&').filter { it.contains('=') }.associate { kv ->
            val (k, v) = kv.split('=', limit = 2)
            val o = ByteArrayOutputStream()
            var i = 0
            while (i < v.length) {
                val c = v[i]
                if (c == '%' && i + 2 < v.length) {
                    o.write(v.substring(i + 1, i + 3).toInt(16))
                    i += 3
                } else {
                    o.write(if (c == '+') ' '.code else c.code)
                    i++
                }
            }
            k to o.toByteArray()
        }
    }
}
