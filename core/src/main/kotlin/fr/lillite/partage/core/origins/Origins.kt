package fr.lillite.partage.core.origins

import fr.lillite.partage.core.i18n.Texts
import java.text.Normalizer

/*
 * « Origines, projets et licences » (DOC-16): reads docs/ORIGINES.md and docs/PROJETS.md, copied
 * into the app at build time, so the app shows exactly what the repository documents, offline.
 * Pure Kotlin: the tables are Markdown pipe tables, read row by row; nothing is typed twice.
 */

/** Rough category of a status cell (DOC-16.4); the original wording is always kept beside it. */
enum class StatusKind(private val labelKey: String) {
    DONE("origins.status.done"),
    IN_PROGRESS("origins.status.in_progress"),
    PLANNED("origins.status.planned"),
    DROPPED("origins.status.dropped"),
    OTHER("origins.status.other"),
    ;

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)

    companion object {
        /** Same prefixes, in the same order, as CATEGORIES in .github/scripts/verifier-origines.py (OriginsTest compares them). */
        internal val PREFIXES = listOf(
            DONE to listOf("fait", "mesure", "couvert"),
            IN_PROGRESS to listOf("en cours", "partiel", "dans le moteur", "compile", "cache", "a afficher"),
            PLANNED to listOf("prevu", "a faire", "valide", "propose"),
            DROPPED to listOf("ecarte", "reporte", "non fait", "abandonne"),
        )

        fun of(status: String): StatusKind {
            val s = fold(status)
            return PREFIXES.firstOrNull { (_, starts) -> starts.any { s.startsWith(it) } }?.first ?: OTHER
        }
    }
}

/** Where a feature comes from, for the filter (DOC-16.9). */
enum class OriginKind(private val labelKey: String) {
    EMULE("origins.kind.emule"), BITTORRENT("origins.kind.bittorrent"), TOOLS("origins.kind.tools"), PROTOCOLS("origins.kind.protocols"), OWN("origins.kind.own");

    /** In the user's language (CF-62). */
    val label: String get() = Texts.get(labelKey)
}

data class Feature(
    val id: String,
    val family: String,
    val function: String,
    val cited: String,
    val emule: String,
    val bittorrent: String,
    val tools: String,
    val protocols: String,
    val code: String,
    val mix: String,
    val licence: String,
    val status: String,
) {
    val kind: StatusKind by lazy { StatusKind.of(status) }

    /** Kinds of origin named in the row; « Création maison » when none is. */
    val origins: Set<OriginKind> by lazy {
        buildSet {
            if (filled(emule)) add(OriginKind.EMULE)
            if (filled(bittorrent)) add(OriginKind.BITTORRENT)
            if (filled(tools)) add(OriginKind.TOOLS)
            if (filled(protocols)) add(OriginKind.PROTOCOLS)
            if (isEmpty()) add(OriginKind.OWN)
        }
    }

    /** Every column with its French heading, in document order, for the detail sheet. */
    val columns: List<Pair<String, String>>
        get() = listOf(
            "Fonction" to function, "Source citée" to cited, "eMule" to emule, "BitTorrent" to bittorrent,
            "Outils" to tools, "Protocoles" to protocols, "Code" to code, "Mélange" to mix, "Licence" to licence, "Statut" to status,
        )

    internal val haystack: String by lazy { fold(listOf(id, family, function, cited, emule, bittorrent, tools, protocols, code, mix, licence, status).joinToString(" ")) }
}

data class Family(val code: String, val source: String, val count: Int)

data class Dropped(val function: String, val seenIn: String, val reason: String, val document: String)

data class Counts(val total: Int, val done: Int, val inProgress: Int, val planned: Int, val other: Int)

class Origins(
    val families: List<Family>,
    val features: List<Feature>,
    val dropped: List<Dropped>,
    /** Family → identifiers whose origin no written source gives. */
    val notFound: Map<String, List<String>>,
) {
    val counts: Counts by lazy { countsOf(features) }

    /** Builds every search text now (on the loading thread), not at the first letter typed (DOC-16.15). */
    fun prepare(): Origins = apply {
        features.forEach { f ->
            f.haystack
            f.kind
            f.origins
        }
    }

    /** DOC-16.8, 16.9: every word of the query must appear somewhere in the row, accents and case ignored. */
    fun filter(
        query: String = "",
        families: Set<String> = emptySet(),
        kinds: Set<StatusKind> = emptySet(),
        origins: Set<OriginKind> = emptySet(),
    ): List<Feature> {
        val words = fold(query).split(' ').filter { it.isNotBlank() }
        return features.filter { f ->
            (families.isEmpty() || f.family in families) &&
                (kinds.isEmpty() || f.kind in kinds) &&
                (origins.isEmpty() || f.origins.any { it in origins }) &&
                words.all { it in f.haystack }
        }
    }

    companion object {
        private val FAMILY_LINE = Regex("""^Lignes de cette famille : \[origines/([A-Z]+)\.md]\(origines/\1\.md\)\.$""")
        private val FAMILY_TITLE = Regex("""^# Famille ([A-Z]+) de docs/ORIGINES\.md$""")

        /**
         * docs/ORIGINES.md whole again: each line « Lignes de cette famille : [origines/XX.md](origines/XX.md). »
         * is replaced by docs/origines/XX.md, without its « # Famille XX … » title, the blank line after it,
         * and the « ../ » that starts its relative links. Same rule as .github/scripts/origines_familles.py
         * (OriginsAssemblyTest and test_origines_familles.py read the same example). [family] gives the text
         * of a family file, or null; a missing or malformed one is an error, never a silent gap.
         */
        fun assemble(origines: String, family: (String) -> String?): String =
            origines.replace("\r\n", "\n").split("\n").joinToString("\n") { line ->
                val code = FAMILY_LINE.find(line)?.groupValues?.get(1) ?: return@joinToString line
                val text = family(code) ?: error("docs/origines/$code.md introuvable (renvoyé par docs/ORIGINES.md)")
                val lines = text.replace("\r\n", "\n").split("\n")
                check(FAMILY_TITLE.find(lines[0])?.groupValues?.get(1) == code && lines.size >= 2 && lines[1].isEmpty()) {
                    "docs/origines/$code.md doit commencer par « # Famille $code de docs/ORIGINES.md » puis une ligne vide"
                }
                lines.drop(2).joinToString("\n").removeSuffix("\n").replace("](../", "](")
            }

        fun countsOf(list: List<Feature>): Counts {
            val by = list.groupingBy { it.kind }.eachCount()
            return Counts(
                list.size, by[StatusKind.DONE] ?: 0, by[StatusKind.IN_PROGRESS] ?: 0, by[StatusKind.PLANNED] ?: 0,
                (by[StatusKind.DROPPED] ?: 0) + (by[StatusKind.OTHER] ?: 0),
            )
        }

        fun parse(markdown: String): Origins {
            val families = mutableListOf<Family>()
            val features = mutableListOf<Feature>()
            val dropped = mutableListOf<Dropped>()
            val notFound = linkedMapOf<String, List<String>>()
            for ((heading, rows) in sections(markdown)) {
                when {
                    heading == "Résumé" -> families += rows.mapNotNull(::family)

                    heading == "Fonctions écartées" -> dropped += rows.filter { it.size >= 3 }.map { Dropped(it[0], it[1], it[2], it.getOrElse(3) { "" }) }

                    heading.startsWith("Origine non retrouvée") -> rows.filter { it.size >= 2 }.forEach { r ->
                        notFound[r[0]] = r[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    }

                    FAMILY.matches(heading) -> features += rows.mapNotNull { feature(heading, it) }
                }
            }
            // DOC-16.10: a family's count is computed from its rows; the summary table only names it and its source.
            val counted = families.map { f -> f.copy(count = features.count { it.family == f.code }) }
            return Origins(counted, features, dropped, notFound)
        }

        /** A line of the summary table: « | [ED](#ed) | source | »; its count is filled in by parse(). */
        private fun family(r: List<String>): Family? {
            val code = SUMMARY_CODE.find(r.getOrElse(0) { "" })?.groupValues?.get(1) ?: return null
            return Family(code, r.getOrElse(1) { "" }, 0)
        }

        /** A row of a family table, with its 11 columns, or null for anything else. */
        private fun feature(family: String, r: List<String>): Feature? =
            if (r.size >= 11 && ID.matches(r[0])) Feature(r[0], family, r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8], r[9], r[10]) else null

        private val FAMILY = Regex("[A-Z]{1,4}")
        private val SUMMARY_CODE = Regex("""^\[(\w+)]""")
        private val ID = Regex("[A-Z]{1,4}-[0-9A-Z]+(?:-[0-9A-Z]+)*")
    }
}

/** One project of PROJETS.md (DOC-16.11). Missing columns are empty strings. */
data class Project(
    val section: String,
    val subsection: String,
    val name: String,
    val link: String?,
    val linkText: String,
    val version: String,
    val licence: String,
    val role: String,
    val usage: String,
    val coordinates: String,
) {
    /** Shipped inside the app's APK (DOC-16.12): vendored code, compiled engines, runtime libraries. */
    val shipped: Boolean by lazy {
        val r = fold(role)
        val u = fold(usage)
        when {
            section.startsWith("1.") -> true
            section.startsWith("2.") -> "compile" in r && "outil" !in r
            section.startsWith("4.") && subsection.isEmpty() -> NOT_SHIPPED_STARTS.none { u.startsWith(it) } && NOT_SHIPPED.none { it in u }
            else -> false
        }
    }

    /** Licence without its parenthesis (« MIT (`…/LICENSE.md`) » → « MIT »), to group the licence tab. */
    val licenceGroup: String by lazy { plain(licence).substringBefore(" (").trim().ifBlank { "à confirmer" } }

    internal val haystack: String by lazy { fold(listOf(section, subsection, name, linkText, version, licence, role, usage, coordinates).joinToString(" ")) }
}

/** Usages of section 4 that never reach the APK: tests, tools, emulators, fuzzing, measures, unused. */
private val NOT_SHIPPED_STARTS = listOf("tests", "module ")
private val NOT_SHIPPED = listOf("tests seulement", "outil", "emulateur", "fuzzing", "profil de reference et des mesures", "non utilisee")

class Projects(val projects: List<Project>) {
    val sections: List<String> get() = projects.map { it.section }.distinct()

    fun filter(query: String = "", section: String? = null): List<Project> {
        val words = fold(query).split(' ').filter { it.isNotBlank() }
        return projects.filter { p -> (section == null || p.section == section) && words.all { it in p.haystack } }
    }

    /** Components in the APK grouped by licence, licences sorted by name (DOC-16.12). */
    fun shippedByLicence(): Map<String, List<Project>> =
        projects.filter { it.shipped }.groupBy { it.licenceGroup }.entries
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key })
            .associateTo(LinkedHashMap()) { it.key to it.value }

    companion object {
        fun parse(markdown: String): Projects {
            val out = mutableListOf<Project>()
            var section = ""
            var subsection = ""
            var header: List<String>? = null
            for (line in markdown.lines()) {
                when {
                    line.startsWith("## ") -> {
                        section = line.removePrefix("## ").trim()
                        subsection = ""
                        header = null
                    }

                    line.startsWith("### ") -> {
                        subsection = line.removePrefix("### ").trim()
                        header = null
                    }

                    line.startsWith("|") -> {
                        val cells = cells(line)
                        val h = header
                        if (h == null) header = cells else if (!cells.all { it.matches(SEPARATOR) }) out += project(section, subsection, h, cells)
                    }

                    else -> header = null
                }
            }
            return Projects(out.filter { it.name.isNotBlank() && !it.section.startsWith("Tenir") })
        }

        private fun project(section: String, subsection: String, header: List<String>, cells: List<String>): Project {
            fun col(vararg names: String): String {
                val i = header.indexOfFirst { h -> names.any { h.startsWith(it) } }
                return if (i >= 0) cells.getOrElse(i) { "" } else ""
            }

            // Every matching column, joined (section 8 has both « Données » and « Utilisée par »).
            fun cols(vararg names: String): String =
                header.indices.filter { i -> names.any { header[i].startsWith(it) } }
                    .map { cells.getOrElse(it) { "" } }.filter { filled(it) }.joinToString(" ; ")

            val linkCell = col("Lien")
            val link = LINK.find(linkCell)
            return Project(
                section = section,
                subsection = subsection,
                name = cells.getOrElse(0) { "" },
                link = link?.groupValues?.get(2)?.takeIf { it.startsWith("https://") },
                linkText = link?.groupValues?.get(1) ?: linkCell,
                version = col("Version"),
                licence = col("Licence"),
                role = col("Rôle"),
                usage = cols("Ce que nous", "Utilisée par", "Ce qui", "Données"),
                coordinates = col("Coordonnées", "Identifiant"),
            )
        }
    }
}

/** Lower case, accents removed, Markdown marks dropped: how both lists are searched. */
fun fold(s: String): String =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "").replace(BOLD_CODE, "")

private val MARKS = Regex("""\p{M}+""")
private val BOLD_CODE = Regex("[*`]")
private val LINK = Regex("""\[([^\]]*)]\(([^)\s]+)\)""")
private val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
private val SEPARATOR = Regex(":?-+:?")

/**
 * A Markdown cell as plain text for the screen (DOC-16.7): links keep their text, code and bold
 * marks go, « <br> » becomes a line break. The link targets stay available through [links].
 */
fun plain(cell: String): String =
    cell.replace(LINK, "$1")
        .replace(BR, "\n")
        .replace("**", "").replace("`", "").replace("\\|", "|").trim()

/** Every https link of a cell, as (text, address); other schemes are never offered (DOC-16.14). */
fun links(cell: String): List<Pair<String, String>> =
    LINK.findAll(cell)
        .map { it.groupValues[1].replace("`", "") to it.groupValues[2] }
        .filter { it.second.startsWith("https://") }.toList()

private fun filled(cell: String) = cell.isNotBlank() && cell.trim() != "—" && cell.trim() != "-"

private fun Feature.isEmpty() = !filled(emule) && !filled(bittorrent) && !filled(tools) && !filled(protocols)

/** Cells of a pipe-table row; « \| » inside a cell stays a bar. */
internal fun cells(line: String): List<String> {
    val body = line.trim().removePrefix("|").removeSuffix("|")
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var i = 0
    while (i < body.length) {
        val c = body[i]
        if (c == '\\' && i + 1 < body.length && body[i + 1] == '|') { cur.append('|'); i += 2; continue }
        if (c == '|') { out += cur.toString().trim(); cur.clear() } else cur.append(c)
        i++
    }
    out += cur.toString().trim()
    return out
}

/** « ## heading » → data rows of the tables under it (header and separator rows dropped). */
private fun sections(markdown: String): List<Pair<String, List<List<String>>>> {
    val out = mutableListOf<Pair<String, MutableList<List<String>>>>()
    var inTable = false
    for (line in markdown.lines()) {
        val table = line.startsWith("|")
        when {
            line.startsWith("## ") -> out += line.removePrefix("## ").trim() to mutableListOf()

            // The first line of a table is its header; separator rows carry nothing.
            table && inTable && out.isNotEmpty() -> cells(line).takeUnless { c -> c.all { it.matches(SEPARATOR) } }?.let { out.last().second += it }
        }
        inTable = table
    }
    return out
}
