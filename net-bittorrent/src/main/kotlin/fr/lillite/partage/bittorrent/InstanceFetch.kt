package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.index.ImportHistory
import fr.lillite.partage.core.index.ImportSpace
import fr.lillite.partage.core.index.InstanceHarvest
import fr.lillite.partage.core.index.InstanceState
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/** RS-102: why the import of the user's own instance waits. */
internal const val INSTANCE_WIFI = "En données mobiles : l'import de ton instance attend le Wi-Fi"

/**
 * RS-102: one call to the user's own instance (bitmagnet, magneticow): GET, or POST of JSON, with
 * its password (HTTP Basic) when one is set, the answer read whole (a page of 100 torrents).
 */
internal object InstanceFetch {
    private const val CONNECT_MS = 20_000
    private const val READ_MS = 120_000
    const val MAX_BYTES = 16 * 1024 * 1024

    /** On the user's own network (a box, a NAS, the phone itself): reached directly, never through a proxy. */
    fun onLocalNetwork(url: String): Boolean = fr.lillite.partage.core.index.HomeNetwork.onLocalNetwork(url)

    /** A password goes in clear (http) only on the user's own network; elsewhere https only. */
    fun passwordSafe(url: String, password: String): Boolean = fr.lillite.partage.core.index.HomeNetwork.passwordSafe(url, password)

    /**
     * How the instance is reached: directly on the user's own network (never by the system's proxy
     * either), else through the side proxy, never around it; a password never in clear elsewhere.
     */
    fun route(instance: InstanceHarvest.Instance, password: String, sideProxy: () -> Proxy?): Proxy {
        require(instance.valid()) { "Adresse de l'instance invalide" }
        require(passwordSafe(instance.base, password)) { "Mot de passe jamais envoyé en clair hors de chez toi : utilise une adresse https://" }
        return if (onLocalNetwork(instance.base)) Proxy.NO_PROXY else sideProxy() ?: error("Le proxy demande un identifiant : import impossible")
    }

    /** One pass of the instance into [index], under its own list, Wi-Fi asked first and before each call. */
    @Suppress("LongParameterList")
    fun pass(
        index: DhtIndex,
        history: ImportHistory,
        state: InstanceState,
        instance: InstanceHarvest.Instance,
        call: (String, String?) -> String,
        pause: ImportPause,
        onProgress: (Int) -> Unit,
        space: ImportSpace?,
        metered: () -> Boolean,
        sleep: (Long) -> Unit = Thread::sleep,
    ): Int {
        require(instance.valid()) { "Adresse de l'instance invalide" }
        check(!metered()) { INSTANCE_WIFI }
        val harvest = InstanceHarvest(instance, call, state, sleep = sleep)
        val part = HarvestPass.Part(instance.origin) { stop -> harvest.pages(stop).map { HarvestPass.Page(it.torrents) } }
        return HarvestPass(index, history, instance.origin, INSTANCE_WIFI).run(listOf(part), pause, onProgress, space, metered)
    }

    private const val ERROR_BYTES = 4096

    /** The first bytes of an answer (readNBytes is Android 13 and later only). */
    private fun head(input: java.io.InputStream): ByteArray {
        val buf = ByteArray(ERROR_BYTES)
        var n = 0
        while (n < buf.size) {
            val r = input.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return buf.copyOf(n)
    }

    /** A refusal told as such; any other answer with the instance's own message (GraphQL tells why it refused a query). */
    private fun checkAnswer(code: Int, body: () -> String?) {
        if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) throw IOException("L'instance refuse l'identifiant ou le mot de passe ($code)")
        if (code == HttpURLConnection.HTTP_OK) return
        val why = body()?.let { b -> Regex(""""message"\s*:\s*"([^"]{1,200})"""").find(b)?.groupValues?.get(1) }
        throw IOException("L'instance a répondu $code" + (why?.let { " : $it" } ?: ""))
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
            checkAnswer(c.responseCode) { runCatching { c.errorStream?.use { e -> String(head(e), Charsets.UTF_8) } }.getOrNull() }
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
