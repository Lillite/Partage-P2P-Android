package fr.lillite.partage.core

import java.io.File
import java.io.RandomAccessFile

/**
 * JR-15: the last lines of i2pd's own journal, for the diagnostic file. i2pd writes to a file of
 * its own (« --logfile »), which no report showed, so an I2P problem could not be explained.
 *
 * Its lines name what must not leave the phone: our destinations (b32 addresses and base64
 * destinations), router identities, the I2P sites reached, and the addresses and ports of peers
 * and of our own router. They are always masked here, whether or not the user asked for the
 * report to be cleaned; with a [ReportScrubber] the same IP address keeps the same stand-in as in
 * the rest of the report (I2P names all become the same mark).
 */
object I2pdLog {
    /** Journal lines kept at most, and the end of the file read to find them. */
    const val MAX_LINES = 3_000
    const val MAX_BYTES = 1L shl 20

    /** The last lines of [file], masked; empty when the file is missing or unreadable. */
    fun tail(file: File, cleaner: ReportScrubber? = null, maxLines: Int = MAX_LINES, maxBytes: Long = MAX_BYTES): List<String> {
        if (!file.isFile) return emptyList()
        val raw = runCatching {
            RandomAccessFile(file, "r").use { f ->
                val length = f.length()
                val from = (length - maxBytes).coerceAtLeast(0)
                f.seek(from)
                val bytes = ByteArray((length - from).toInt())
                f.readFully(bytes)
                var text = String(bytes, Charsets.UTF_8)
                // a read from the middle starts inside a line (unless it starts right after one): that piece is dropped
                if (from > 0 && !startsALine(f, from)) text = text.substringAfter('\n', "")
                // the line i2pd is still writing may stop inside an address: it waits for the next report
                if (!text.endsWith('\n')) text = text.substringBeforeLast('\n', "")
                text
            }
        }.getOrDefault("")
        return raw.lineSequence().filter { it.isNotBlank() }.toList().takeLast(maxLines).map { mask(it, cleaner) }
    }

    private fun startsALine(f: RandomAccessFile, at: Long): Boolean {
        f.seek(at - 1)
        val before = f.read()
        f.seek(at)
        return before == '\n'.code
    }

    /** One line of i2pd's journal with its private parts hidden. */
    fun mask(line: String, cleaner: ReportScrubber? = null): String {
        // I2P's own names first: a base64 destination can hold what looks like an address
        var s = B32.replace(line, "[b32].b32.i2p")
        s = BASE64.replace(s, "[i2p]")
        // a site's name says which I2P sites and trackers the user reaches
        s = SITE.replace(s) { m -> if (m.value.endsWith(".b32.i2p", ignoreCase = true)) m.value else "[site].i2p" }
        s = cleaner?.scrub(s) ?: Journal.redact(s)
        s = IPV4.replace(s, "[IP]")
        // a clock (« 12:34:56 ») looks like a short address: only a full one or one with « :: » is one
        s = IPV6.replace(s) { m -> if ("::" in m.value || m.value.count { it == ':' } >= 7) "[IP]" else m.value }
        // our own port is published with our router: never next to an address
        return PORT.replace(s) { m -> m.groupValues[1] + ":[port]" }
    }

    private val B32 = Regex("(?i)\\b[a-z2-7]{52,56}\\.b32\\.i2p\\b")

    /** I2P base64 (« - » and « ~ » in place of « + » and « / »): identities are 44 characters, destinations hundreds. */
    private val BASE64 = Regex("(?<![A-Za-z0-9~-])[A-Za-z0-9~-]{43,}={0,2}(?![A-Za-z0-9~-])")

    /** What a cleaner may have left: an IPv4 address, with or without its port. */
    private val IPV4 = Regex("(?<![\\d.])(?:\\d{1,3}\\.){3}\\d{1,3}(?!\\.?\\d)")

    /** What may be an IPv6 address, bracketed or not (checked further in [mask]). */
    private val IPV6 = Regex("(?<![0-9A-Za-z:])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?:%\\w+)?(?::\\d{1,5})?(?![0-9A-Za-z:])")

    /** A readable I2P name (« tracker2.postman.i2p »). */
    private val SITE = Regex("(?i)(?<![\\w.\\[-])[a-z0-9][a-z0-9-]*(?:\\.[a-z0-9-]+)*\\.i2p\\b")

    /** A port right after an address that was masked (ours or a cleaner's stand-in), bracketed or not. */
    private val PORT = Regex("(\\[IP]]?|IP-\\d+]?):\\d{1,5}(?!\\d)")

    /** Where the app's router writes it: « i2pd/i2pd.log » in the app's files. */
    fun file(filesDir: File): File = File(File(filesDir, "i2pd"), "i2pd.log")
}
