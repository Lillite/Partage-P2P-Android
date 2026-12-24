package fr.lillite.partage.search.seedbox.remote

import mockwebserver3.Dispatcher
import mockwebserver3.MockWebServer
import javax.net.ssl.SSLSocketFactory

/** A started fake server answering with [d]. */
internal fun serve(d: Dispatcher) = MockWebServer().apply {
    dispatcher = d
    start(java.net.InetAddress.getByName("127.0.0.1"), 0)
}

/** A started fake HTTPS server showing the certificate of [factory]. */
internal fun serveTls(factory: SSLSocketFactory) = MockWebServer().apply {
    useHttps(factory)
    // IPv4 loopback by its address: « localhost » can resolve to ::1 first on the CI machines,
    // where the server does not listen
    start(java.net.InetAddress.getByName("127.0.0.1"), 0)
}
