package fr.lillite.partage

import android.content.Context
import androidx.core.content.edit
import fr.lillite.partage.core.i18n.Texts
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * « Nouveautés » (CF-60): assets/nouveautes.txt holds sections that start with « # title », each
 * followed by lines. A section is shown once, the first time an installed version carries it.
 * A « ## 2026-12-09 » line dates the sections below it: the full history (every version, newest
 * first) groups them by that date. Each change adds its own section, written for the user.
 */
object WhatsNew {
    /**
     * A section: [title] (French) is its key everywhere (sections seen, « Y aller »); [shownTitle] and
     * [shownLines] are what the screen shows, in the app's language (LG-6), the French when no translation fits.
     */
    data class Section(
        val title: String,
        val lines: List<String>,
        val date: LocalDate? = null,
        val shownTitle: String = title,
        val shownLines: List<String> = lines,
    )

    /** The sections of one day, for the history. */
    data class Day(val date: LocalDate?, val sections: List<Section>)

    fun read(context: Context): List<Section> = runCatching {
        val french = context.assets.open("nouveautes.txt").bufferedReader().use { parse(it.readText()) }
        // LG-6: in English, the sections of nouveautes-en.txt (same order, same lines: robot RL-24)
        if (Texts.language == Texts.BASE) {
            french
        } else {
            val english = runCatching { context.assets.open("nouveautes-en.txt").bufferedReader().use { parse(it.readText()) } }.getOrDefault(emptyList())
            translated(french, english)
        }
    }.getOrDefault(emptyList())

    /**
     * LG-6: each French section takes the English one at the same place of the same day, if that day has as many
     * sections and that section as many lines; otherwise the French one is shown (never a wrong translation).
     */
    fun translated(french: List<Section>, english: List<Section>): List<Section> {
        val byDay = english.groupBy { it.date }
        val place = HashMap<LocalDate?, Int>()
        val frDays = french.groupingBy { it.date }.eachCount()
        return french.map { s ->
            val n = place.merge(s.date, 1, Int::plus)!! - 1
            val en = byDay[s.date]?.takeIf { it.size == frDays[s.date] }?.getOrNull(n)
            if (en == null || en.lines.size != s.lines.size) s else s.copy(shownTitle = en.title, shownLines = en.lines)
        }
    }

    fun parse(text: String): List<Section> {
        val out = ArrayList<Section>()
        var title: String? = null
        var date: LocalDate? = null
        var sectionDate: LocalDate? = null
        val lines = ArrayList<String>()
        fun flush() { title?.let { t -> out += Section(t, lines.toList(), sectionDate) }; lines.clear(); title = null }
        text.lineSequence().map { it.trim() }.forEach { l ->
            when {
                l.startsWith("## ") -> { flush(); date = runCatching { LocalDate.parse(l.removePrefix("## ").trim()) }.getOrNull() }
                l.startsWith("# ") -> { flush(); title = l.removePrefix("# ").trim(); sectionDate = date }
                l.isNotEmpty() && title != null -> lines += l.removePrefix("- ").trim()
            }
        }
        flush()
        return out
    }

    /** Every section grouped by day, newest day first, and in each day the newest section first. */
    fun history(sections: List<Section>): List<Day> =
        sections.withIndex().groupBy { it.value.date }
            .map { (d, s) -> Day(d, s.sortedByDescending { it.index }.map { it.value }) }
            .sortedWith(compareByDescending<Day> { it.date ?: LocalDate.MIN })

    /** « 9 décembre 2026 » (in [locale]); [first] for the sections before the first date. */
    fun label(date: LocalDate?, locale: Locale = Locale.FRENCH, first: String = "Premières versions"): String =
        date?.format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale)) ?: first

    fun titles(context: Context): List<String> = read(context).map { it.title }

    /** The sections that arrived with an update: those not seen yet; none on a fresh install (nothing changed for that user). */
    fun freshTitles(all: List<String>, seen: List<String>, onboarded: Boolean): Set<String> =
        if (onboarded) all.filter { it !in seen }.toSet() else emptySet()

    /**
     * The sections marked « Nouveau » in the history: computed once per installed version, on its
     * first opening, and kept until the next update (the window marks them seen on that opening).
     */
    @Suppress("DEPRECATION")
    fun fresh(context: Context, seen: List<String>, onboarded: Boolean): Set<String> = runCatching {
        val p = context.getSharedPreferences("nouveautes", Context.MODE_PRIVATE)
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        if (p.getLong("version", -1) == version) return@runCatching p.getStringSet("titres", null).orEmpty()
        val fresh = freshTitles(titles(context), seen, onboarded)
        p.edit { putLong("version", version); putStringSet("titres", fresh) }
        fresh
    }.getOrDefault(emptySet())
}
