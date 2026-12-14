package fr.lillite.partage.core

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
    enum class Part(val id: String, val title: String, val help: String) {
        DESCRIPTION("description", "Ce que tu as constaté", "Le texte que tu écris ci-dessous, facultatif"),
        APP("appli", "Appli et téléphone", "Version, modèle du téléphone, Android, mémoire et stockage libres"),
        NETWORKS("reseaux", "Réseaux", "Connexion, état de BitTorrent et d'eMule, index DHT, pare-feu IPv6"),
        TRANSFERS("transferts", "Transferts", "Chaque transfert : réseau, état, avancement, débits, pairs, erreur"),
        FLUX("flux", "Flux", "Le Flux en chiffres seulement : nombre de flux, dernière lecture, erreurs"),
        SETTINGS("reglages", "Réglages", "Tous les réglages, mots de passe et clés masqués"),
        CRASHES("plantages", "Rapports de plantage", "Les traces des arrêts de l'appli"),
        JOURNAL("journal", "Journal complet de l'appli", "Tout le journal gardé sur le téléphone, sur plusieurs jours (le plus gros)"),
        RECENT("dernieres-lignes", "Dernières lignes du journal", "Les 1 500 dernières lignes, avec leurs détails"),
        CONTEXT("contexte", "État de l'appli", "Ce qu'il faut pour reproduire : version, réseaux, réglages changés, mémoire"),
        ANOMALIES("anomalies", "Anomalies détectées", "Ce qui marche mal sans planter"),
        DURATIONS("durees", "Durées mesurées", "Temps des opérations surveillées et nombre de lentes"),
        ACTIONS("actions", "Derniers gestes", "Les derniers écrans ouverts et boutons touchés"),
        ANDROID("android", "Journal Android de l'appli", "Les 5 000 dernières lignes d'Android pour ce processus"),
        ;


        companion object {
            fun byId(id: String): Part? = entries.firstOrNull { it.id == id }

            /** Ids read back from the settings; unknown ones (an older or newer version) are ignored. */
            fun parse(ids: Collection<String>): Set<Part> = ids.mapNotNullTo(LinkedHashSet()) { byId(it) }
        }
    }

    /** Ready-made choices (JD-7). */
    enum class Preset(val label: String, val parts: Set<Part>) {
        ALL("Tout", Part.entries.toSet()),

        /** What « Signaler un bug » put in its report: the short parts. */
        BUG("Rapport de bug", setOf(Part.DESCRIPTION, Part.CRASHES, Part.CONTEXT, Part.ANOMALIES, Part.ACTIONS, Part.DURATIONS, Part.RECENT)),
        CRASHES("Plantages seulement", setOf(Part.APP, Part.CRASHES)),
        NONE("Rien", emptySet()),
        ;


        companion object {
            /** The preset that matches exactly this choice, or null for a choice of one's own. */
            fun of(parts: Set<Part>): Preset? = entries.firstOrNull { it.parts == parts }
        }
    }

    /** The parts short enough, and always cleaned, for the public relay and a GitHub ticket (JD-19). */
    val PUBLIC_PARTS: Set<Part> = Preset.BUG.parts

    /** Default of the settings: every part (the diagnostic of before). */
    val DEFAULT_IDS: Set<String> = Part.entries.mapTo(LinkedHashSet()) { it.id }

    /** One part's content: [write] gives its lines one by one to the function it receives. */
    class Section(val part: Part, val write: ((String) -> Unit) -> Unit)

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
                        val line = filter(l)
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

    /** Copies a plain file to [out], compressed when [gzip] (JD-12). */
    fun copy(plain: File, out: OutputStream, gzip: Boolean) {
        if (gzip) GZIPOutputStream(out, 64 * 1024).use { z -> plain.inputStream().use { it.copyTo(z, 64 * 1024) } }
        else plain.inputStream().use { it.copyTo(out, 64 * 1024) }
    }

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
    private val dictionary: List<Regex> = trackerValues.asSequence()
        .map { it.trim() }.filter { it.length >= 3 }.distinct()
        .sortedByDescending { it.length }
        .chunked(300)
        // whole words only: a short site id (« abc ») must not cut « abcdef » in two
        .map { chunk -> Regex(WORD_START + chunk.joinToString("|") { Regex.escape(it) } + WORD_END, RegexOption.IGNORE_CASE) }
        .toList()

    fun mask(line: String): String {
        var s = Journal.redact(line)
        for (r in dictionary) s = r.replace(s, MASK)
        if (s.indexOf('.') >= 0) s = DOMAIN.replace(s) { m -> if (PrivateTrackers.isKnownPrivateHost(m.value)) MASK else m.value }
        return s
    }

    companion object {
        const val MASK = "[tracker privé]"
        private const val WORD_START = """(?<![\p{L}\p{N}])(?:"""
        private const val WORD_END = """)(?![\p{L}\p{N}])"""

        /** A host name: two labels or more, the last one letters (so 1.2.3.4 and 1.0.2 are left alone). */
        private val DOMAIN = Regex("""(?<![\w.-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\.)+[A-Za-z]{2,24}(?![\w-])""")
    }
}
