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
 * The signature is exact and cheap to read on Linux: a TCP connection *to our port* whose
 * receive queue (on aMule's side) is non-empty and unchanged for [stuckMs]. A healthy reader
 * empties it within milliseconds. Off Linux (no /proc/net/tcp) it never reports anything.
 */
class AmuleStallWatch(private val ourPort: Int, private val stuckMs: Long = 10_000) {
    private val seen = HashMap<String, Pair<Long, Long>>() // connection -> (rx bytes, since)

    /** Called about once a second; true when aMule has stopped reading a connection from us. */
    fun stalled(now: Long = System.currentTimeMillis()): Boolean {
        val current = HashMap<String, Long>()
        for (name in listOf("/proc/net/tcp", "/proc/net/tcp6")) {
            val lines = runCatching { File(name).readLines() }.getOrNull() ?: continue
            for (line in lines.drop(1)) {
                val p = line.trim().split(Regex("\\s+"))
                if (p.size < 5 || p[3] != "01") continue // ESTABLISHED only
                val remotePort = p[2].substringAfterLast(':').toIntOrNull(16) ?: continue
                if (remotePort != ourPort) continue
                val rx = p[4].substringAfter(':').toLongOrNull(16) ?: continue
                if (rx > 0) current[p[1]] = rx
            }
        }
        seen.keys.retainAll(current.keys)
        var stuck = false
        for ((k, rx) in current) {
            val before = seen[k]
            if (before == null || before.first != rx) seen[k] = rx to now
            else if (now - before.second >= stuckMs) stuck = true
        }
        return stuck
    }

    fun reset() = seen.clear()
}

