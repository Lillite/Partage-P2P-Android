package fr.lillite.partage.search.seedbox.remote.interop

import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.SendOptions
import fr.lillite.partage.search.seedbox.remote.RemoteClient
import fr.lillite.partage.search.seedbox.remote.RemotePriority
import fr.lillite.partage.search.seedbox.remote.RemoteState
import fr.lillite.partage.search.seedbox.remote.Remotes
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

/**
 * LE-38..LE-42 against the real clients started by search/interop/clients-distants.sh (CI job
 * « clients-distants » of interop.yml): qBittorrent latest, Transmission 4.0 and the latest
 * Transmission. Skipped when the file of endpoints is missing (a developer's machine).
 */
abstract class RemoteInteropTest(private val name: String) {
    private val endpoints: Map<String, List<String>> = System.getProperty("remote.endpoints")?.let(::File)?.takeIf { it.isFile }?.readLines()
        ?.mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].split('|') } }?.toMap().orEmpty()

    private val http = OkHttpClient()

    // the test's own thread: the daemons answer in real time, no virtual clock
    @Test fun drivesTheRealClient() = runBlocking {
        assumeTrue("aucun fichier de clients (machine de développement)", System.getProperty("remote.endpoints")?.let { File(it).isFile } == true)
        val e = endpoints[name] ?: error("$name n'a pas démarré sur la machine de la CI (voir le journal du job)")
        val c = Remotes.client(SeedboxConfig(name, name, SeedboxKind.valueOf(e[0]), e[1], e[2], e[3]), http = http)!!
        val st = c.status()
        println("$name : ${st.version}, ${st.protocol} (attendu ${e[4]})")
        assertTrue(st.version, st.version.isNotBlank())
        // LE-42: Transmission 4.1 and later speak JSON-RPC 2.0; older ones the RPC protocol
        if (e[0] == "TRANSMISSION") assertEquals(st.version, if (atLeast41(st.version)) "JSON-RPC 2.0" else "RPC", st.protocol)
        scenario(c)
    }

    private fun atLeast41(version: String): Boolean {
        val n = Regex("""(\d+)\.(\d+)""").find(version)?.destructured?.let { (a, b) -> a.toInt() to b.toInt() } ?: return false
        return n.first > 4 || (n.first == 4 && n.second >= 1)
    }

    private suspend fun scenario(c: RemoteClient) {
        val (bytes, hash) = smallTorrent()
        c.addTorrent(bytes, "essai.torrent", SendOptions(paused = true))
        val t = until("ajouté") { c.torrents().firstOrNull { it.hash.equals(hash, true) } }
        assertEquals("essai", t.name)
        val files = c.files(t.hash)
        assertEquals(listOf("a.bin", "b.bin"), files.map { it.name.substringAfterLast('/') })
        c.setPriority(t.hash, listOf(1), RemotePriority.SKIP)
        until("fichier ignoré") { c.files(t.hash).getOrNull(1)?.takeIf { it.priority == RemotePriority.SKIP } }
        c.start(listOf(t.hash))
        until("démarré") { c.torrents().firstOrNull { it.hash == t.hash }?.takeIf { it.state != RemoteState.STOPPED } }
        c.stop(listOf(t.hash))
        until("arrêté") { c.torrents().firstOrNull { it.hash == t.hash }?.takeIf { it.state == RemoteState.STOPPED } }
        c.setTorrentLimits(listOf(t.hash), 200_000, 100_000)
        c.setGlobalLimits(500_000, 0)
        until("limite globale") { c.status().takeIf { it.downLimit in 490_000..520_000 } }
        c.setAltSpeed(true)
        until("tortue") { c.status().takeIf { it.altSpeed } }
        c.setAltSpeed(false)
        until("tortue coupée") { c.status().takeIf { !it.altSpeed } }
        c.setGlobalLimits(0, 0)
        c.trackers(t.hash) // read without error
        c.peers(t.hash)
        c.recheck(listOf(t.hash))
        c.reannounce(listOf(t.hash))
        c.addMagnet("magnet:?xt=urn:btih:${"c".repeat(40)}&dn=aimant", SendOptions(paused = true))
        until("aimant ajouté") { c.torrents().firstOrNull { it.hash.equals("c".repeat(40), true) } }
        c.remove(listOf(t.hash, "c".repeat(40)), deleteFiles = true)
        until("supprimés") { c.torrents().takeIf { l -> l.none { it.hash == t.hash || it.hash.equals("c".repeat(40), true) } } }
    }

    private suspend fun <T : Any> until(what: String, check: suspend () -> T?): T {
        repeat(60) {
            check()?.let { return it }
            delay(500)
        }
        error("pas atteint en 30 s : $what")
    }

    /** A small two-file .torrent (v1), and its info hash. No data exists: the client only reads it. */
    private fun smallTorrent(): Pair<ByteArray, String> {
        val piece = 16384
        val pieces = ByteArrayOutputStream()
        // a.bin 20 000 bytes + b.bin 10 000 bytes of zeros, as one stream cut in pieces
        val data = ByteArray(30_000)
        for (off in data.indices step piece) pieces.write(MessageDigest.getInstance("SHA-1").digest(data.copyOfRange(off, minOf(off + piece, data.size))))
        val info = ByteArrayOutputStream().apply {
            write("d5:filesld6:lengthi20000e4:pathl5:a.binee".toByteArray())
            write("d6:lengthi10000e4:pathl5:b.bineee".toByteArray())
            write("4:name5:essai12:piece lengthi${piece}e6:pieces${pieces.size()}:".toByteArray())
            write(pieces.toByteArray())
            write("e".toByteArray())
        }.toByteArray()
        val hash = MessageDigest.getInstance("SHA-1").digest(info).joinToString("") { "%02x".format(it) }
        val torrent = ByteArrayOutputStream().apply {
            write("d4:info".toByteArray())
            write(info)
            write("e".toByteArray())
        }.toByteArray()
        return torrent to hash
    }
}

/** qBittorrent, latest static build (Web API 2.x). */
class RemoteQbtInteropTest : RemoteInteropTest("qbittorrent")

/** Transmission 4.0 (older RPC protocol). */
class RemoteTransmission40InteropTest : RemoteInteropTest("transmission40")

/** Latest Transmission (JSON-RPC 2.0 since 4.1). */
class RemoteTransmissionInteropTest : RemoteInteropTest("transmission41")
