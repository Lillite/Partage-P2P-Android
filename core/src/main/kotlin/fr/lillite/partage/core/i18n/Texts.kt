package fr.lillite.partage.core.i18n

import java.text.MessageFormat
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * CF-62 (LG-4): the words the engines show to the user, without Android, so that the future desktop version
 * reads the same tables. French is the original language ([BASE]); every other language is a table of its own
 * next to it, `messages_<language>.properties`, read as UTF-8. A key missing from a language falls back to French,
 * then to the key itself, so a forgotten line never shows an empty text.
 */
object Texts {
    /** The table everything falls back to: French, the language the app is written in. */
    const val BASE = "fr"

    /** The languages that have a table, in the order the language picker shows them. */
    val LANGUAGES = listOf("fr", "en")

    private const val PATH = "/fr/lillite/partage/core/i18n/messages"

    @Volatile private var current: Locale = Locale.FRANCE

    private val tables = ConcurrentHashMap<String, Map<String, String>>()

    /** The language the engines speak; set by the app from the user's choice (or the phone's language). */
    var locale: Locale
        get() = current
        set(value) { current = value }

    /** The language really used: one that has a table, French otherwise. */
    val language: String get() = current.language.takeIf { it in LANGUAGES } ?: BASE

    /** The language numbers are written in: French separators unless the app speaks another language with a table. */
    fun numbers(): Locale = if (language == BASE) Locale.FRANCE else current

    /** The table of [language], loaded once (empty when the file does not exist). */
    fun table(language: String): Map<String, String> = tables.getOrPut(language) {
        val name = if (language == BASE) "$PATH.properties" else "${PATH}_$language.properties"
        val stream = Texts::class.java.getResourceAsStream(name) ?: return@getOrPut emptyMap()
        val p = Properties()
        stream.reader(Charsets.UTF_8).use { p.load(it) }
        p.stringPropertyNames().associateWith { p.getProperty(it) }
    }

    /** The raw text of [key] in the current language, French when it has no translation. */
    fun raw(key: String, language: String = this.language): String =
        table(language)[key] ?: table(BASE)[key] ?: key

    /** The text of [key] with its values in place (`{0}`, `{1}`… as in [MessageFormat]). */
    fun get(key: String, vararg args: Any?): String {
        val pattern = raw(key)
        if (args.isEmpty()) return pattern
        // Whole numbers go in as written (a port, a year, an id: never « 6 881 »); sizes and rates come
        // already written by Format. An apostrophe is a quote for MessageFormat: doubled, so that
        // « l'appli » stays as written (a text of these tables never needs a literal brace).
        val values = args.map { if (it is Int || it is Long) it.toString() else it }.toTypedArray()
        return runCatching { MessageFormat(pattern.replace("'", "''"), numbers()).format(values) }.getOrDefault(pattern)
    }

    /** The `{n}` placeholders a text uses, to check that a translation keeps all of them. */
    fun placeholders(text: String): Set<Int> =
        Regex("""\{(\d+)[,}]""").findAll(text).map { it.groupValues[1].toInt() }.toSet()
}

/**
 * A message from an engine to the user: a key of [Texts] and its values. Engines return this instead of a
 * finished French sentence, and the screen turns it into words with [text], in the user's language.
 */
data class Msg(val key: String, val args: List<Any?> = emptyList()) {
    constructor(key: String, vararg values: Any?) : this(key, values.toList())

    fun text(): String = Texts.get(key, *args.toTypedArray())

    override fun toString(): String = text()
}
