package fr.lillite.partage.core.backup

import fr.lillite.partage.core.net.WhileOpen
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/** PN-25: where a phone listens, that outlives a cut of its Wi-Fi and a change of its address. */
internal class MovingSocket(private val name: String, private var address: InetAddress?, private val pauseMs: Long) : AutoCloseable {
    @Volatile private var closed = false

    @Volatile private var socket = listening(address, 0)
    val port: Int get() = socket.localPort

    private fun listening(at: InetAddress?, port: Int) = ServerSocket().apply {
        reuseAddress = true
        try {
            bind(InetSocketAddress(at, port))
        } catch (e: IOException) {
            close()
            throw e
        }
    }

    /** Listens again, at [to]; on the same port when it is free there. False when it is not possible now. */
    fun move(to: InetAddress): Boolean = synchronized(this) {
        if (closed) return false
        val port = socket.localPort
        // the same address and port are free only once the old socket is closed
        runCatching { socket.close() }
        val next = runCatching { listening(to, port) }.recoverCatching { listening(to, 0) }.getOrNull() ?: return false
        address = to
        socket = next
        true
    }

    /** Another socket in place of the [dead] one, the same for whoever connects: its code is on a screen. */
    private fun again(dead: ServerSocket): Boolean = synchronized(this) {
        if (closed || socket !== dead) return true
        runCatching { dead.close() }
        socket = runCatching { listening(address, dead.localPort) }.getOrNull() ?: return false
        true
    }

    /** The next connection, null once [close] is called. */
    fun next(): Socket? {
        while (!closed) {
            val now = socket
            var asked = 0
            // Android ends the sockets of an address the phone lost, for good: after some failures, another one is needed
            WhileOpen.next(name, { closed || now.isClosed || ++asked > DEAD_AFTER }) { now.accept() }?.let { return it }
            if (!again(now)) Thread.sleep(pauseMs)
        }
        return null
    }

    override fun close() {
        synchronized(this) { closed = true }
        runCatching { socket.close() }
    }

    private companion object {
        /** Asked twice at each failure. */
        const val DEAD_AFTER = 10
    }
}
