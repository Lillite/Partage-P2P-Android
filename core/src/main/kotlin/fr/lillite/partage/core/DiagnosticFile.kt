package fr.lillite.partage.core

import fr.lillite.partage.core.i18n.Texts
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.GZIPOutputStream

/**
 * The single diagnostic file (cahier JD): the user ticks the parts to put in it, the file is
 * written part after part as a stream (a journal of several days never sits whole in memory),
 * every line through one filter (the report cleaner, or only the secrets and private trackers
 * mask), and the same snapshot then feeds the preview and every way out (Downloads, a place
 * picked in Android's picker, the share menu).
 *
 * Android-free: the app gives each part's lines, this object only lays them out.
 */
object DiagnosticFile {
    /** The parts, in the order they appear in the file (JD-6). */
    enum class Part(val id: String, private val titleKey: String, private val helpKey: String) {
        DESCRIPTION("description", "diag.part.description.title", "diag.part.description.help"),
        APP("appli", "diag.part.app.title", "diag.part.app.help"),
        NETWORKS("reseaux", "diag.part.networks.title", "diag.part.networks.help"),
        TRANSFERS("transferts", "diag.part.transfers.title", "diag.part.transfers.help"),
        FLUX("flux", "diag.part.flux.title", "diag.part.flux.help"),
        SETTINGS("reglages", "diag.part.settings.title", "diag.part.settings.help"),
        CRASHES("plantages", "diag.part.crashes.title", "diag.part.crashes.help"),
        JOURNAL("journal", "diag.part.journal.title", "diag.part.journal.help"),
        RECENT("dernieres-lignes", "diag.part.recent.title", "diag.part.recent.help"),
        CONTEXT("contexte", "diag.part.context.title", "diag.part.context.help"),
        ANOMALIES("anomalies", "diag.part.anomalies.title", "diag.part.anomalies.help"),
        DURATIONS("durees", "diag.part.durations.title", "diag.part.durations.help"),
        ACTIONS("actions", "diag.part.actions.title", "diag.part.actions.help"),
        ANDROID("android", "diag.part.android.title", "diag.part.android.help"),
        ;

        /** In the user's language (CF-62). */
        val title: String get() = Texts.get(titleKey)

        /** In the user's language (CF-62). */
        val help: String get() = Texts.get(helpKey)


        companion object {
            fun byId(id: String): Part? = entries.firstOrNull { it.id == id }

            /** Ids read back from the settings; unknown ones (an older or newer version) are ignored. */
            fun parse(ids: Collection<String>): Set<Part> = ids.mapNotNullTo(LinkedHashSet()) { byId(it) }
        }
    }

    /** Ready-made choices (JD-7). */
    enum class Preset(private val labelKey: String, val parts: Set<Part>) {
        ALL("diag.preset.all", Part.entries.toSet()),

        /** What « Signaler un bug » put in its report: the short parts. */
        BUG("diag.preset.bug", setOf(Part.DESCRIPTION, Part.CRASHES, Part.CONTEXT, Part.ANOMALIES, Part.ACTIONS, Part.DURATIONS, Part.RECENT)),
        CRASHES("diag.preset.crashes", setOf(Part.APP, Part.CRASHES)),
        NONE("diag.preset.none", emptySet()),
        ;

        /** In the user's language (CF-62). */
        val label: String get() = Texts.get(labelKey)


        companion object {
            /** The preset that matches exactly this choice, or null for a choice of one's own. */
            fun of(parts: Set<Part>): Preset? = entries.firstOrNull { it.parts == parts }
        }
    }

    /** The parts short enough, and always cleaned, for the public relay and a GitHub ticket (JD-19). */
    val PUBLIC_PARTS: Set<Part> = Preset.BUG.parts

    /** Default of the settings: every part (the diagnostic of before). */
    val DEFAULT_IDS: Set<String> = Part.entries.mapTo(LinkedHashSet()) { it.id }

    /**
     * One part's content: [write] gives its lines one by one to the function it receives. A
     * [filtered] part passes its lines through the file's filter itself (the journal of several
     * days, filtered on several threads, JD-32): [write] then only lays them out.
     */
    class Section(val part: Part, val filtered: Boolean, val write: ((String) -> Unit) -> Unit) {
        constructor(part: Part, write: ((String) -> Unit) -> Unit) : this(part, false, write)
    }

    /** What was written of one part: its size and its beginning, for the preview (JD-14). */
    data class Written(val part: Part, val bytes: Long, val lines: Int, val head: String, val error: String? = null)

    data class Result(val bytes: Long, val parts: List<Written>)

    const val HEAD_CHARS = 20_000

    /** File name (JD-20): the moment only, never anything of the user. */
    fun fileName(at: Long, gzip: Boolean, zone: TimeZone = TimeZone.getDefault()): String {
        val f = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).apply { timeZone = zone }
        return "diagnostic-partage-" + f.format(Date(at)) + if (gzip) ".txt.gz" else ".txt"
    }

    fun mime(gzip: Boolean) = if (gzip) "application/gzip" else "text/plain"

    /**
     * Writes [header] then, in the order of [Part], each section whose part is in [chosen], every
     * line passed through [filter]. A section that fails leaves a line saying so and the rest goes on.
     */
    // DG-53: [out] may be a packed stream ([packed]): the sizes told are those of the text
    fun write(out: OutputStream, header: String, sections: List<Section>, chosen: Set<Part>, filter: (String) -> String): Result {
        val counting = CountingStream(out)
        val w = BufferedWriter(OutputStreamWriter(counting, Charsets.UTF_8), 64 * 1024)
        val done = ArrayList<Written>()
        header.lineSequence().forEach { w.write(filter(it)); w.write("\n") }
        for (s in sections.filter { it.part in chosen }.sortedBy { it.part.ordinal }) {
            w.write("\n\n")
            w.write("==================== ${s.part.title} ====================\n")
            w.flush()
            val start = counting.count
            val head = StringBuilder()
            var lines = 0
            val error = runCatching {
                s.write { raw ->
                    raw.lineSequence().forEach { l ->
                        val line = if (s.filtered) l else filter(l)
                        w.write(line); w.write("\n"); lines++
                        if (head.length < HEAD_CHARS) head.append(line.take(HEAD_CHARS - head.length)).append('\n')
                    }
                }
            }.exceptionOrNull()?.let { e ->
                val m = "(illisible : ${e.javaClass.simpleName})"
                w.write(m); w.write("\n"); head.append(m)
                m
            }
            if (lines == 0 && error == null) { w.write("(aucun)\n"); head.append("(aucun)") }
            w.flush()
            done += Written(s.part, counting.count - start, lines, head.toString().trimEnd(), error)
        }
        w.flush()
        return Result(counting.count, done)
    }

    /**
     * [out], compressed when [gzip] (JD-12). DG-53: the file is written compressed from the start; a
     * complete journal took a gigabyte of storage in clear before, then was compressed at each way out.
     */
    fun packed(out: OutputStream, gzip: Boolean): OutputStream = if (gzip) GZIPOutputStream(out, 64 * 1024) else out

    /** Copies the finished file to [out], as it is. */
    fun copy(file: File, out: OutputStream) { file.inputStream().use { it.copyTo(out, 64 * 1024) } }

    private class CountingStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
        override fun flush() = out.flush()
        override fun close() = out.close()
    }
}

/**
 * Always on, cleaning or not (JD-11): passwords, keys and passkeys ([Journal.redact]), the
 * values the app knows to be of private trackers (addresses and names of sites with an
 * account, added indexers), and any domain of a known private tracker (Prowlarr's list,
 * [PrivateTrackers]) become « [tracker privé] ».
 */
class PrivateMask(trackerValues: Collection<String>) {
    // whole words only: a short site id (« abc ») must not cut « abcdef » in two; one pass whatever
    // their number (JD-31)
    private val dictionary = PhraseSet(trackerValues.asSequence().map { it.trim() }.filter { it.length >= 3 }.distinct().toList(), wholeWords = true)

    fun mask(line: String): String {
        var s = Journal.redact(line)
        s = dictionary.replace(s) { MASK }
        // most lines (addresses in numbers) skip the host pattern (JD-31)
        if (TextScan.hasDotThenLetters(s)) s = DOMAIN.replace(s) { m -> if (PrivateTrackers.isKnownPrivateHost(m.value)) MASK else m.value }
        return s
    }

    companion object {
        const val MASK = "[tracker privé]"

        /** A host name: two labels or more, the last one letters (so 1.2.3.4 and 1.0.2 are left alone). */
        private val DOMAIN = Regex("""(?<![\w.-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z]{2,24}(?![\w-])""")
    }
}
