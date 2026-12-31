package fr.lillite.partage.bittorrent

import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL

/**
 * RS-102: one call to the user's own instance (bitmagnet, magneticow): GET, or POST of JSON, with
 * its password (HTTP Basic) when one is set, the answer read whole (a page of 100 torrents).
 */
internal object InstanceFetch {
    private const val CONNECT_MS = 20_000
    private const val READ_MS = 120_000
    const val MAX_BYTES = 16 * 1024 * 1024
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /** On the user's own network (a box, a NAS, the phone itself): reached directly, never through a proxy. */
    fun onLocalNetwork(url: String): Boolean = runCatching {
        val host = URI(url).host ?: return false
        if (host.endsWith(".local", true) || host.equals("localhost", true)) return true
        // a literal address only (a name is never looked up here: no DNS request before the rule)
        val literal = host.trim('[', ']')
        if (!IPV4.matches(literal) && ':' !in literal) return false
        val a = InetAddress.getByName(literal)
        a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || (a.address.size == 16 && (a.address[0].toInt() and 0xfe) == 0xfc)
    }.getOrDefault(false)

    /** A password goes in clear (http) only on the user's own network; elsewhere https only. */
    fun passwordSafe(url: String, password: String): Boolean = password.isEmpty() || url.startsWith("https://", true) || onLocalNetwork(url)

    private fun checkAnswer(code: Int) {
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) throw IOException("L'instance refuse l'identifiant ou le mot de passe ($code)")
        if (code != HttpURLConnection.HTTP_OK) throw IOException("L'instance a répondu $code")
    }

    fun read(url: String, body: String?, user: String, password: String, open: (URL) -> HttpURLConnection): String {
        val c = open(URL(url))
        try {
            c.connectTimeout = CONNECT_MS
            c.readTimeout = READ_MS
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "PartageP2P")
            c.setRequestProperty("Accept", "application/json")
            if (user.isNotEmpty() || password.isNotEmpty()) {
                val token = java.util.Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
                c.setRequestProperty("Authorization", "Basic $token")
            }
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            checkAnswer(c.responseCode)
            return c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("Réponse de l'instance trop grande")
                }
                out.toString("UTF-8")
            }
        } finally {
            c.disconnect()
        }
    }
}
