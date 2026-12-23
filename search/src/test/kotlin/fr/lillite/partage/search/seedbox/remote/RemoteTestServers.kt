package fr.lillite.partage.search.seedbox.remote

import mockwebserver3.Dispatcher
import mockwebserver3.MockWebServer
import javax.net.ssl.SSLSocketFactory

/** A started fake server answering with [d]. */
internal fun serve(d: Dispatcher) = MockWebServer().apply {
    dispatcher = d
    start()
}

/** A started fake HTTPS server showing the certificate of [factory]. */
internal fun serveTls(factory: SSLSocketFactory) = MockWebServer().apply {
    useHttps(factory)
    start()
}
