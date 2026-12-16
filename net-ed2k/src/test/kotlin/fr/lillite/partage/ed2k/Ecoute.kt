package fr.lillite.partage.ed2k

import java.net.InetSocketAddress
import java.net.Socket

/**
 * Waits until [host]:[port] accepts a TCP connection. `Ed2kEngine.start()` only starts the
 * session thread; the port opens when that thread runs `listen()`. A test that connects to the
 * engine waits for this, not for the session object (ticket #156).
 */
internal fun awaitListening(host: String, port: Int, timeoutMs: Long = 30_000) {
    val until = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < until) {
        val open = runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 200) } }.isSuccess
        if (open) return
        Thread.sleep(20)
    }
    throw AssertionError("$host:$port n'écoute pas après $timeoutMs ms")
}
