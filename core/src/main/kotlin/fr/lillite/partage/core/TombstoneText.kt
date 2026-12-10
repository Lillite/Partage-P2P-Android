package fr.lillite.partage.core

/**
 * Turns the native crash trace Android hands over (ApplicationExitInfo.getTraceInputStream for
 * REASON_CRASH_NATIVE: a « tombstone » in protobuf, AOSP system/core/debuggerd/proto/tombstone.proto)
 * into the text tombstone developers know: signal, cause, abort message, the faulting thread with
 * every native and Java frame, the other threads in short, the app's own libraries with their
 * BuildId (to symbolize), and the end of the process's Android log (DG-2).
 *
 * Plain wire-format reading, no dependency; unknown fields are skipped, so newer Android versions
 * that add fields still decode. Returns null when the bytes are not a tombstone.
 */
object TombstoneText {

    class Frame(val relPc: Long, val function: String, val offset: Long, val file: String, val buildId: String)
    class Thread(val id: Int, val name: String, val frames: List<Frame>, val notes: List<String>)
    class Decoded(
        /** The whole readable tombstone. */
        val text: String,
        /** Signal and faulting thread only: what the crash signature is computed on (DG-3). */
        val crashText: String,
    )

    fun decode(bytes: ByteArray, otherThreadFrames: Int = 8, logLines: Int = 60): Decoded? = runCatching { decodeOrThrow(bytes, otherThreadFrames, logLines) }.getOrNull()

    private fun decodeOrThrow(bytes: ByteArray, otherThreadFrames: Int, logLines: Int): Decoded? {
        // A long tombstone can be cut by the read limit: what was read before the cut (signal,
        // causes, threads come first) is kept.
        val top = Msg.parse(bytes, partial = true) ?: return null
        val pid = top.int(5)
        val tid = top.int(6)
        val threads = top.all(16).mapNotNull { entry ->
            val e = Msg.parse(entry) ?: return@mapNotNull null
            val t = e.bytes(2)?.let(Msg::parse) ?: return@mapNotNull null
            thread(t)
        }
        if (threads.isEmpty() && top.bytes(10) == null) return null
        val crashing = threads.firstOrNull { it.id == tid } ?: threads.firstOrNull()
        val signal = top.bytes(10)?.let(Msg::parse)
        val head = buildString {
            appendLine("*** Plantage natif (tombstone décodé) ***")
            top.string(2)?.let { appendLine("Empreinte du système : $it") }
            top.string(4)?.let { appendLine("Heure : $it") }
            appendLine("Processus : pid $pid, fil en faute $tid" + (crashing?.let { " « ${it.name} »" } ?: ""))
            top.strings(9).takeIf { it.isNotEmpty() }?.let { appendLine("Commande : " + it.joinToString(" ")) }
            top.int(20).takeIf { it > 0 }?.let { appendLine("En marche depuis : $it s") }
            if (signal != null) {
                val num = signal.int(1)
                val name = signal.string(2).orEmpty()
                val code = signal.int(3)
                val codeName = signal.string(4).orEmpty()
                append("Signal $num ($name), code $code ($codeName)")
                if (signal.long(8) != 0L) append(", adresse fautive 0x" + java.lang.Long.toHexString(signal.long(9)))
                if (signal.long(5) != 0L) append(", envoyé par pid ${signal.int(7)} uid ${signal.int(6)}")
                appendLine()
            }
            top.all(15).mapNotNull { Msg.parse(it)?.string(1) }.forEach { appendLine("Cause : $it") }
            top.string(14)?.takeIf { it.isNotBlank() }?.let { appendLine("Message d'abandon : $it") }
            top.all(21).mapNotNull(Msg::parse).forEach { d ->
                appendLine("Détail : ${d.bytes(1)?.toString(Charsets.UTF_8).orEmpty()} = ${d.bytes(2)?.toString(Charsets.UTF_8).orEmpty()}")
            }
        }
        val crashBlock = crashing?.let { t -> "Fil en faute « ${t.name} » (tid ${t.id}) :\n" + frames(t.frames, Int.MAX_VALUE) + t.notes.joinToString("") { "    note : $it\n" } }.orEmpty()
        val others = threads.filter { it !== crashing }
        val text = buildString {
            append(head)
            appendLine()
            append(crashBlock)
            if (others.isNotEmpty()) {
                appendLine()
                appendLine("Autres fils (${others.size}) :")
                for (t in others) {
                    appendLine("  « ${t.name} » (tid ${t.id}) :")
                    append(frames(t.frames, otherThreadFrames).prependIndent("  "))
                    if (t.frames.size > otherThreadFrames) appendLine("      … ${t.frames.size - otherThreadFrames} cadres de plus")
                }
            }
            val libs = top.all(17).mapNotNull(Msg::parse)
                .mapNotNull { m -> m.string(7)?.let { n -> n to m.string(8).orEmpty() } }
                // Code only (never a mapped download, whose name is the user's): app libraries and compiled code.
                .filter { (n, _) -> isAppCode(n) }
                .distinctBy { it.first }
            if (libs.isNotEmpty()) {
                appendLine()
                appendLine("Bibliothèques de l'appli :")
                libs.forEach { (n, id) -> appendLine("  $n" + (if (id.isNotEmpty()) " (BuildId: $id)" else "")) }
            }
            val logs = top.all(18).mapNotNull(Msg::parse).flatMap { b -> b.all(2).mapNotNull(Msg::parse) }
                .map { l -> "${l.string(1).orEmpty()} ${l.int(3)} ${priority(l.int(4))} ${l.string(5).orEmpty()}: ${l.string(6).orEmpty().trimEnd()}" }
            if (logs.isNotEmpty()) {
                appendLine()
                appendLine("Journal Android du processus (fin) :")
                logs.takeLast(logLines).forEach { appendLine("  $it") }
            }
        }
        return Decoded(text, head + "\n" + crashBlock)
    }

    private val CODE_EXT = Regex("\\.(so|apk|oat|odex|vdex|art|dex)$")

    /** An app library or compiled code (`…/base.apk!libtorrent4j.so`, `…/oat/arm64/base.odex`), never a data file. */
    internal fun isAppCode(name: String): Boolean =
        (name.contains("fr.lillite.partage") && name.startsWith("/data/app/") && (CODE_EXT.containsMatchIn(name) || name.contains(".apk!"))) ||
            (CODE_EXT.containsMatchIn(name) && (name.contains("libtorrent") || name.contains("libpartage") || name.contains("i2pd")) && !name.contains("/storage/") && !name.contains("/files/"))

    private fun thread(t: Msg): Thread = Thread(
        id = t.int(1),
        name = t.string(2).orEmpty(),
        frames = t.all(4).mapNotNull(Msg::parse).map { f ->
            Frame(f.long(1), f.string(4).orEmpty(), f.long(5), f.string(6).orEmpty(), f.string(8).orEmpty())
        },
        notes = t.strings(7),
    )

    /** One line per frame, in debuggerd's own layout (`#00 pc 0000… file (function+off) (BuildId: …)`), which [CrashSignature] reads. */
    fun frames(list: List<Frame>, max: Int): String = buildString {
        list.take(max).forEachIndexed { i, f ->
            append("    #").append(i.toString().padStart(2, '0')).append(" pc ").append(java.lang.Long.toHexString(f.relPc).padStart(16, '0'))
            append("  ").append(f.file.ifEmpty { "<inconnu>" })
            if (f.function.isNotEmpty()) append(" (").append(f.function).append('+').append(f.offset).append(')')
            if (f.buildId.isNotEmpty()) append(" (BuildId: ").append(f.buildId).append(')')
            append('\n')
        }
    }

    private fun priority(p: Int) = when (p) { 2 -> "V"; 3 -> "D"; 4 -> "I"; 5 -> "W"; 6 -> "E"; 7 -> "F"; else -> p.toString() }

    /** A protobuf message read once: field number → its raw values (varints as Long, length-delimited as bytes). */
    internal class Msg private constructor(private val fields: Map<Int, List<Any>>) {
        fun all(n: Int): List<ByteArray> = fields[n].orEmpty().filterIsInstance<ByteArray>()
        fun bytes(n: Int): ByteArray? = all(n).lastOrNull()
        fun string(n: Int): String? = bytes(n)?.toString(Charsets.UTF_8)
        fun strings(n: Int): List<String> = all(n).map { it.toString(Charsets.UTF_8) }
        fun long(n: Int): Long = (fields[n]?.lastOrNull() as? Long) ?: 0L
        fun int(n: Int): Int = long(n).toInt()

        companion object {
            /** Null when the bytes are not a well-formed message. */
            /** [partial]: a message cut short keeps the fields read before the cut. */
            fun parse(b: ByteArray, partial: Boolean = false): Msg? {
                val out = HashMap<Int, MutableList<Any>>()
                var i = 0
                fun varint(): Long {
                    var shift = 0
                    var r = 0L
                    while (true) {
                        require(i < b.size && shift < 64)
                        val x = b[i++].toInt() and 0xFF
                        r = r or ((x and 0x7F).toLong() shl shift)
                        if (x < 0x80) return r
                        shift += 7
                    }
                }
                var complete = false
                val ok = runCatching {
                    while (i < b.size) {
                        val key = varint()
                        val field = (key ushr 3).toInt()
                        require(field > 0)
                        when ((key and 7).toInt()) {
                            0 -> out.getOrPut(field) { ArrayList() }.add(varint())
                            1 -> { require(i + 8 <= b.size); var v = 0L; for (k in 0 until 8) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k)); i += 8; out.getOrPut(field) { ArrayList() }.add(v) }
                            2 -> {
                                val len = varint()
                                require(len >= 0 && len <= b.size - i)
                                out.getOrPut(field) { ArrayList() }.add(b.copyOfRange(i, i + len.toInt()))
                                i += len.toInt()
                            }
                            5 -> { require(i + 4 <= b.size); var v = 0L; for (k in 0 until 4) v = v or ((b[i + k].toLong() and 0xFF) shl (8 * k)); i += 4; out.getOrPut(field) { ArrayList() }.add(v) }
                            else -> error("type de fil inconnu")
                        }
                    }
                    complete = true
                }.isSuccess
                return if (ok && complete || partial && out.isNotEmpty()) Msg(out) else null
            }
        }
    }
}
