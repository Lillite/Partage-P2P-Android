package fr.lillite.partage.core.net

import fr.lillite.partage.core.i18n.Texts
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * OPT-20: a free and widely shared torrent for the speed trial: the current long-term Ubuntu image,
 * read from the page of its publisher at each trial, so that it never points to an old version.
 */
data class FreeImage(val name: String, val iso: String, val torrent: ByteArray) {
    override fun equals(other: Any?) = other is FreeImage && other.iso == iso
    override fun hashCode() = iso.hashCode()

    companion object {
        const val SITE = "https://releases.ubuntu.com/"
        private const val PAGE_MAX = 2 shl 20
        private const val TORRENT_MAX = 5 shl 20
        private const val TIMEOUT_MS = 15_000
        private val VERSION = Regex("""href="(\d\d)\.04(?:\.\d+)?/"""")
        private val IMAGE = Regex("""href="(ubuntu-[\d.]+-desktop-amd64\.iso)\.torrent"""")

        /** The newest long-term versions listed (April of the even years), newest first. */
        fun versions(page: String): List<String> =
            VERSION.findAll(page).map { it.groupValues[1].toInt() }.filter { it % 2 == 0 }.distinct().sortedDescending().map { "$it.04" }.toList()

        /** The image of a version page that has a torrent; the last point release comes last on the page. */
        fun image(page: String): String? = IMAGE.findAll(page).map { it.groupValues[1] }.maxWithOrNull(compareBy({ it.length }, { it }))

        /** Finds the image and its .torrent; a version announced but not yet published is skipped. */
        fun find(site: String = SITE): FreeImage {
            var failure: IOException? = null
            for (v in versions(String(get(site, PAGE_MAX)))) {
                val folder = "$site$v/"
                val name = try {
                    image(String(get(folder, PAGE_MAX)))
                } catch (e: IOException) {
                    failure = e
                    null
                } ?: continue
                return FreeImage(name, folder + name, get("$folder$name.torrent", TORRENT_MAX))
            }
            throw failure ?: IOException(Texts.get("net.speed.noImage", URL(site).host))
        }

        private fun get(url: String, max: Int): ByteArray {
            val c = NetGuard.open(URL(url))
            try {
                c.connectTimeout = TIMEOUT_MS
                c.readTimeout = TIMEOUT_MS
                c.setRequestProperty("User-Agent", "PartageP2P")
                if (c.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${c.responseCode}")
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                c.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.size() > max) throw IOException(Texts.get("net.speed.tooLarge", URL(url).host))
                    }
                }
                return out.toByteArray()
            } finally {
                c.disconnect()
            }
        }
    }
}
