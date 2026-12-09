package fr.lillite.partage

import android.content.Context

/**
 * « Nouveautés » (CF-60): assets/nouveautes.txt holds sections that start with « # title », each
 * followed by lines. A section is shown once, the first time an installed version carries it.
 */
object WhatsNew {
    data class Section(val title: String, val lines: List<String>)

    fun read(context: Context): List<Section> = runCatching {
        context.assets.open("nouveautes.txt").bufferedReader().use { parse(it.readText()) }
    }.getOrDefault(emptyList())

    fun parse(text: String): List<Section> {
        val out = ArrayList<Section>()
        var title: String? = null
        val lines = ArrayList<String>()
        fun flush() { title?.let { t -> out += Section(t, lines.toList()) }; lines.clear() }
        text.lineSequence().map { it.trim() }.forEach { l ->
            when {
                l.startsWith("# ") -> { flush(); title = l.removePrefix("# ").trim() }
                l.isNotEmpty() && title != null -> lines += l.removePrefix("- ").trim()
            }
        }
        flush()
        return out
    }

    fun titles(context: Context): List<String> = read(context).map { it.title }
}
