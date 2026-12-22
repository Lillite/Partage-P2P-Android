package fr.lillite.partage.search.qbt

import fr.lillite.partage.core.LocalHosts
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * LD-39: the sockets of a qBittorrent plugin's requests (when the user did not allow it this phone
 * and the local network). The address is checked BEFORE the connection is made: a service on the
 * local network never sees a connection (nor a TLS greeting), and a plugin cannot tell an open port
 * from a closed one. [QbtNetGuard] checks the request itself afterwards, on every hop.
 *
 * [proxies] are the proxies the app itself connects through (the I2P router, a proxy set on the
 * phone): they may be on this phone, the plugin never chooses them.
 */
class QbtSockets(private val proxies: () -> List<InetSocketAddress>) : SocketFactory() {
    /** True when [to] is this phone or the local network and not one of the app's [proxies]. */
    fun refused(to: SocketAddress?): Boolean {
        val a = to as? InetSocketAddress ?: return false
        val address = a.address ?: return false
        if (!LocalHosts.reachesLocal(address)) return false
        // an unresolved proxy name on this phone (« localhost ») admits this phone only, never the local network
        return proxies().none { p -> p.port == a.port && (p.address == address || (p.isUnresolved && LocalHosts.isLocalHost(p.hostString) && address.isLoopbackAddress)) }
    }

    private fun check(to: SocketAddress?) {
        if (refused(to)) throw IOException(QbtNetGuard.LOCAL_REFUSED)
    }

    private inner class Guarded : Socket() {
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            check(endpoint)
            super.connect(endpoint, timeout)
        }
    }

    override fun createSocket(): Socket = Guarded()

    override fun createSocket(host: String, port: Int): Socket = Guarded().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        Guarded().apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

    override fun createSocket(host: InetAddress, port: Int): Socket = Guarded().apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        Guarded().apply {
            bind(InetSocketAddress(localAddress, localPort))
            connect(InetSocketAddress(address, port))
        }
}
