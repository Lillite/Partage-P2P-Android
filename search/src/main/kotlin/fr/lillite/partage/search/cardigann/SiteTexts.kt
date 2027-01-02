package fr.lillite.partage.search.cardigann

import fr.lillite.partage.core.i18n.Texts
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * RS-203 to RS-207: the texts of the site definitions (setting names, choices, notes, the site's
 * description) shown in French when the app is in French. Only what is shown changes: the keys, the
 * values kept and the values sent to the site stay the definition's own. A text not known here is
 * shown as the definition gives it, never cut nor guessed. The table is written anew (nothing
 * copied from Jackett); the English texts only serve to recognise a text, and none names a private site.
 */
object SiteTexts {
    @Serializable
    private class Table(
        val libelles: Map<String, String> = emptyMap(),
        val motifsLibelles: List<List<String>> = emptyList(),
        val choix: Map<String, String> = emptyMap(),
        val textes: Map<String, String> = emptyMap(),
        val motifsTextes: List<List<String>> = emptyList(),
        val types: Map<String, String> = emptyMap(),
        val noms: Map<String, String> = emptyMap(),
        val langues: Map<String, String> = emptyMap(),
        val contenus: Map<String, String> = emptyMap(),
        val suites: Map<String, String> = emptyMap(),
        val descriptions: Map<String, String> = emptyMap(),
    )

    private val table: Table by lazy {
        val text = SiteTexts::class.java.getResourceAsStream("textes-sites-fr.json")?.use { String(it.readBytes(), Charsets.UTF_8) }
        text?.let { runCatching { Json { ignoreUnknownKeys = true }.decodeFromString(Table.serializer(), it) }.getOrNull() } ?: Table()
    }
    private val labelPatterns by lazy { table.motifsLibelles.mapNotNull { p -> p.takeIf { it.size == 2 }?.let { Regex(it[0]) to it[1] } } }
    private val textPatterns by lazy { table.motifsTextes.mapNotNull { p -> p.takeIf { it.size == 2 }?.let { Regex(it[0]) to it[1] } } }

    /** "X is a [LANGUAGE] Public|Private|Semi-Private [torrent] [site|tracker|index] [for A / B / C][. more]". */
    private val DESCRIPTION = Regex(
        "^(.+?) is an? (?:([A-Za-z][A-Za-z -]*?) )?(Public|Private|Semi-Private)(?: (torrent))?(?: (site|tracker|index|indexer))?" +
            "(?: (?:for|dedicated to) ([^.]+?))?(\\..*)?$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val SLASH = Regex("\\s*/\\s*")

    /** Reads the table ahead, off the main thread (PF-C15): the screens then never read a file. */
    fun warm() {
        table
        labelPatterns
        textPatterns
    }

    /** The French of a kind of site (public, semi-private, private), or null. */
    fun kind(en: String): String? = table.types[en.lowercase()]

    /** Whether the app shows French (its base language). */
    val french: Boolean get() = Texts.language == Texts.BASE

    /** The French of a setting's name, or null when not known. */
    fun label(en: String): String? = table.libelles[en] ?: labelPatterns.firstOrNull { it.first.matches(en) }?.let { (r, to) -> r.replace(en, to) }

    /** The French of a choice of a list, or null (codes such as FRENCH or MULTi stay as they are). */
    fun option(en: String): String? = table.choix[en]

    /** The French of a note (short HTML), or null. */
    fun text(html: String): String? {
        val t = html.trim()
        return table.textes[t] ?: textPatterns.firstOrNull { it.first.matches(t) }?.let { (r, to) -> r.replace(t, to) }
    }

    /**
     * The French of a site's whole description, or null when any part of it is not known: then the
     * description is shown whole in its own language. Names stay as they are.
     */
    fun description(en: String): String? {
        val t = en.trim()
        return table.descriptions[t] ?: DESCRIPTION.matchEntire(t)?.let(::fromPattern)
    }

    /** The parts of the usual form, each in French, or null as soon as one is not known. */
    private fun fromPattern(g: MatchResult): String? {
        // 1 name, 2 language, 3 kind, 4 « torrent », 5 site or tracker, 6 contents, 7 what follows
        val v = g.groupValues
        val noun = table.noms[v[5].lowercase()]
        // « torrent » is kept: nothing the description says is left out
        val adjective = table.types[v[3].lowercase()]
        val lang = if (v[2].isBlank()) "" else table.langues[v[2].trim().uppercase()]?.let { " $it" }
        val torrent = if (v[4].isBlank()) "" else " de torrents"
        val parts = if (v[6].isBlank()) "" else frenchContents(v[6])?.joinToString(", ", prefix = " : ")
        val rest = v[7].trim().removePrefix(".").trim()
        val more = if (rest.isEmpty()) "" else (table.suites[rest] ?: table.suites["$rest."])?.let { " $it" }
        val pieces = listOf(noun, adjective, lang, parts, more)
        if (pieces.any { it == null }) return null
        return "${v[1]} est un $noun $adjective$lang$torrent$parts.$more"
    }

    private fun frenchContents(contents: String): List<String>? =
        contents.split(SLASH).map { table.contenus[it.trim()] ?: return null }

    /** What the description says the site holds (MOVIES / TV…), in the app's language; empty when it says nothing readable. */
    fun contents(description: String, french: Boolean = this.french): List<String> {
        val g = DESCRIPTION.matchEntire(description.trim()) ?: return emptyList()
        val contents = g.groupValues[6]
        if (contents.isBlank()) return emptyList()
        return if (french) frenchContents(contents).orEmpty() else contents.split(SLASH).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
    }

    /** What to show for [en]: its French when the app is in French and it is known, else [en] itself. */
    fun shown(en: String, french: Boolean = this.french, of: (String) -> String?): String = if (french) of(en) ?: en else en

    /**
     * The choices of a list as shown: each key the definition's own, with its text in the app's
     * language. Choosing one keeps and sends the key, as before (RS-205).
     */
    fun choices(options: Map<*, *>, french: Boolean = this.french): List<Pair<String, String>> =
        options.entries.map { it.key.toString() to shown(it.value.toString(), french, ::option) }
}
