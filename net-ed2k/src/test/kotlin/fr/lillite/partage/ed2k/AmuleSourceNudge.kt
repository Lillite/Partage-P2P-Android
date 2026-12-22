package fr.lillite.partage.ed2k

/**
 * Works around aMule 2.3.3 dropping a client from every file at once (ticket #157).
 *
 * aMule keeps one client object per peer. When we are a source of two of its downloads, we
 * are a real source of one and an "A4AF" source (asked for another file) of the other. When
 * the first download completes, CPartFile::RemoveAllSources(true) tries SwapToAnotherFile;
 * when that swap fails, CDownloadQueue::RemoveSource takes the client off the source list AND
 * the A4AF list of every file. The second file is then left with no source at all ("0/ 0",
 * no "+NN") until aMule asks its server again, every 15 to 20 minutes: far beyond the test.
 *
 * aMule's own next server request would bring us back; this only does it sooner, by adding
 * the same link again (aMule adds a link's sources to a download it already has). Nothing else
 * changes: aMule still asks us for the file, and we still have to send it all. Done only after
 * "no source" has lasted [stuckMs], at most [MAX_NUDGES] times, one "show dl" every 10 s.
 */
class AmuleSourceNudge(
    private val file: String,
    private val link: () -> String,
    private val amulecmd: (String) -> String,
    private val stuckMs: Long = 20_000,
) {
    private var since = 0L
    private var lastLook = 0L

    /** Nudges done, for the test reports. */
    var nudges = 0
        private set

    /** Called often; true when it added the link again. */
    fun check(now: Long = System.currentTimeMillis()): Boolean {
        if (now - lastLook < 10_000) return false
        lastLook = now
        val stuck = hasNoSource(amulecmd("show dl"), file)
        if (!stuck || since == 0L) since = if (stuck) now else 0L
        val due = stuck && now - since >= stuckMs && nudges < MAX_NUDGES
        if (due) {
            nudges++
            since = now
            val out = amulecmd("add " + link()).lines().filter { it.startsWith(" >") }.joinToString(" ")
            println("aMule n'a plus aucune source pour $file (client retiré de tous ses fichiers) : lien rajouté $nudges · $out")
        }
        return due
    }

    companion object {
        internal const val MAX_NUDGES = 5

        /** True when "show dl" lists [file] with no source and no A4AF source ("0/ 0" alone). */
        fun hasNoSource(showDl: String, file: String): Boolean {
            val lines = showDl.lines()
            val i = lines.indexOfFirst { it.trimEnd().endsWith(" $file") }
            if (i < 0 || i + 1 >= lines.size) return false
            return Regex("""\]\s+0/\s+0\s+-""").containsMatchIn(lines[i + 1])
        }
    }
}
