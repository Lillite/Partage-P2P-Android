package fr.lillite.partage.ed2k

import java.io.File

/**
 * Spots an aMule 2.3.3 fault seen under CPU load: it stops reading one connection for good.
 * Everything we sent sits in aMule's kernel receive queue, the same byte count for minutes,
 * while aMule asks nothing more; it only drops the source after its own 40 s timeout and
 * asks again ~29 min later. (Its read path, LibSocketAsio.cpp and EMSocket.cpp, juggles
 * unsynchronised flags between its Asio threads, its timers and its event queue; pinning
 * amuled to one core did not help, so it is not a mere memory-ordering race.)
 *
 * The signature is exact and cheap to read on Linux: a TCP connection *to our port* (or from
 * us to [amulePort]) whose
 * receive queue (on aMule's side) is non-empty and unchanged for [stuckMs]. A healthy reader
 * empties it within milliseconds. Off Linux (no /proc/net/tcp) it never reports anything.
 *
 * The same fault freezes aMule's connection to its server too (#254): the server's
 * OP_FOUNDSOURCES (29 bytes for one source) sits unread, so aMule never learns of us and
 * never connects. With [serverPort] and [amulePid], aMule's own sockets to that port (found by
 * their inodes in /proc/<pid>/fd, so never ours to the same server) are watched as well.
 */
class AmuleStallWatch(
    private val ourPort: Int,
    private val stuckMs: Long = 10_000,
    private val amulePort: Int = 0,
    private val serverPort: Int = 0,
    private val amulePid: () -> Long? = { null },
) {
    /** Times [stalled] said yes, for the test reports. */
    var seen = 0
        private set

    private val conns = HashMap<String, Pair<Long, Long>>() // connection -> (rx bytes, since)

    /** What the last stall was on: "notre connexion" or "sa connexion au serveur", for the reports. */
    var lastOn = ""
        private set

    /** Called about once a second; true when aMule has stopped reading a connection from us (or its server's). */
    fun stalled(now: Long = System.currentTimeMillis()): Boolean {
        val current = HashMap<String, Long>()
        val toServer = HashSet<String>()
        val amuleSockets = if (serverPort == 0) emptySet() else socketInodes(amulePid())
        for (name in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
            val lines = runCatching { File(name).readLines() }.getOrNull() ?: continue
            for (line in lines.drop(1)) {
                val p = line.trim().split(Regex("\\s+"))
                if (p.size < 10 || p[3] != "01") continue // ESTABLISHED only
                val remotePort = p[2].substringAfterLast(':').toIntOrNull(16) ?: continue
                val localPort = p[1].substringAfterLast(':').toIntOrNull(16) ?: continue
                // aMule's end: it connected to us, or (with [amulePort]) we connected to it, or to its server.
                val server = remotePort == serverPort && p[9] in amuleSockets
                val ours = remotePort == ourPort || (amulePort != 0 && localPort == amulePort)
                if (!server && !ours) continue
                val rx = p[4].substringAfter(':').toLongOrNull(16) ?: continue
                if (rx > 0) current[p[1]] = rx
                if (server) toServer += p[1]
            }
        }
        conns.keys.retainAll(current.keys)
        var on: String? = null
        for ((k, rx) in current) {
            val before = conns[k]
            if (before == null || before.first != rx) {
                conns[k] = rx to now
            } else if (now - before.second >= stuckMs) {
                // the server's first when both are stuck: it is the one that hides us from aMule
                on = if (k in toServer) SERVER else on ?: OURS
            }
        }
        on?.let { lastOn = it }
        val stuck = on != null
        if (stuck) seen++
        return stuck
    }

    /** The socket inodes the process [pid] holds (/proc/<pid>/fd links "socket:[inode]"). */
    private fun socketInodes(pid: Long?): Set<String> {
        val fds = pid?.let { File("/proc/$it/fd").listFiles() } ?: return emptySet()
        return fds.mapNotNullTo(HashSet()) { f ->
            runCatching { java.nio.file.Files.readSymbolicLink(f.toPath()).toString() }.getOrNull()
                ?.takeIf { it.startsWith("socket:[") }?.removePrefix("socket:[")?.removeSuffix("]")
        }
    }

    fun reset() = conns.clear()

    private companion object {
        const val SERVER = "sa connexion au serveur"
        const val OURS = "notre connexion"
    }
}

