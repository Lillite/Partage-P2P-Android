package fr.lillite.partage.player.tv

import fr.lillite.partage.core.LocalHosts

/** Plain HTTP to a TV's description: only to an address of the local network, size bounded. */
internal object TvHttp {
    private const val MAX = 256 * 1024
    private const val TIMEOUT_MS = 5_000

    /** [open] is the TV's network (Network.openConnection): never the VPN, LG-14. */
    fun get(url: String, open: (java.net.URL) -> java.net.URLConnection): String {
        val u = java.net.URI(url)
        require(LocalHosts.isLocalAddress(java.net.InetAddress.getByName(u.host))) { "adresse hors du réseau local" }
        val c = open(u.toURL()) as java.net.HttpURLConnection
        c.connectTimeout = TIMEOUT_MS
        c.readTimeout = TIMEOUT_MS
        c.instanceFollowRedirects = false
        try {
            if (c.responseCode != 200) throw java.io.IOException("la télé répond ${c.responseCode}")
            val b = c.inputStream.use { it.readNBytesCompat(MAX + 1) }
            if (b.size > MAX) throw java.io.IOException("description trop longue")
            return b.decodeToString()
        } finally {
            c.disconnect()
        }
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (out.size() < n) {
            val r = read(buf, 0, minOf(buf.size, n - out.size()))
            if (r < 0) break
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }
}
