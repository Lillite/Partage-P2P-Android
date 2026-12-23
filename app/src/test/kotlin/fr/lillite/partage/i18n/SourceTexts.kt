package fr.lillite.partage.i18n

import java.io.File

/**
 * CF-62 (lot L3), for the tests that read a screen's source: the texts moved to res/values strings files are put
 * back in place, in French, so that `source.contains("Créer le torrent")` still checks what the screen shows.
 * `appText(R.string.k)` becomes `"texte"`; `appText(R.string.k, …)` becomes `"texte".format(…)`.
 */
object SourceTexts {
    private val french: Map<String, String> by lazy {
        val dir = listOf(File("src/main/res/values"), File("app/src/main/res/values")).first { it.isDirectory }
        val entry = Regex("""<string name="(\w+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        dir.listFiles { f -> f.name.matches(Regex("""strings(_\w+)?\.xml""")) }.orEmpty().flatMap { f ->
            entry.findAll(f.readText()).map { it.groupValues[1] to unescape(it.groupValues[2]) }.toList()
        }.toMap()
    }

    private fun unescape(xml: String): String {
        val t = if (xml.length >= 2 && xml.startsWith('"') && xml.endsWith('"')) xml.substring(1, xml.length - 1) else xml
        return t.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    }

    /**
     * For a JVM test of a function that calls appText: the French text of each id, with its values put in as
     * Android does (`%1$s`…). The ids are read from R.string by reflection.
     */
    fun useFrench() {
        val names = fr.lillite.partage.R.string::class.java.fields.associate { it.getInt(null) to it.name }
        AppText.forTests = { id, args ->
            val text = french.getValue(names.getValue(id))
            if (args.isEmpty()) text else String.format(java.util.Locale.FRANCE, text, *args)
        }
    }

    /** [source] with every `appText(R.string.k…)` replaced by its French text. */
    fun resolve(source: String): String {
        val plain = Regex("""appText\(R\.string\.(\w+)\)""").replace(source) { m -> french[m.groupValues[1]]?.let { "\"$it\"" } ?: m.value }
        return Regex("""appText\(R\.string\.(\w+), """).replace(plain) { m -> french[m.groupValues[1]]?.let { "\"$it\".format(" } ?: m.value }
    }
}
