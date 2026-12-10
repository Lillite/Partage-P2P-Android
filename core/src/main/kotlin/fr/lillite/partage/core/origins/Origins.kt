package fr.lillite.partage.core.origins

import java.text.Normalizer

/**
 * « Origines, projets et licences » (DOC-16): reads docs/ORIGINES.md and docs/PROJETS.md, copied
 * into the app at build time, so the app shows exactly what the repository documents, offline.
 * Pure Kotlin: the tables are Markdown pipe tables, read row by row; nothing is typed twice.
 */

/** Rough category of a status cell (DOC-16.4); the original wording is always kept beside it. */
enum class StatusKind(val label: String) {
    DONE("Fait"),
    IN_PROGRESS("En cours ou partiel"),
    PLANNED("Prévu"),
    DROPPED("Écarté ou reporté"),
    OTHER("Autre"),
    ;

    companion object {
        fun of(status: String): StatusKind {
            val s = fold(status)
            return when {
                s.startsWith("fait") || s.startsWith("mesure") || s.startsWith("couvert") -> DONE
                s.startsWith("en cours") || s.startsWith("partiel") || s.startsWith("dans le moteur") ||
                    s.startsWith("compile") || s.startsWith("cache") || s.startsWith("a afficher") -> IN_PROGRESS
                s.startsWith("prevu") || s.startsWith("a faire") || s.startsWith("valide") || s.startsWith("propose") -> PLANNED
                s.startsWith("ecarte") || s.startsWith("reporte") || s.startsWith("non fait") || s.startsWith("abandonne") -> DROPPED
                else -> OTHER
            }
        }
    }
}

/** Where a feature comes from, for the filter (DOC-16.9). */
enum class OriginKind(val label: String) { EMULE("eMule"), BITTORRENT("BitTorrent"), TOOLS("Outils"), PROTOCOLS("Protocoles"), OWN("Création maison") }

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
    val kind: StatusKind get() = StatusKind.of(status)

    /** Kinds of origin named in the row; « Création maison » when none is. */
    val origins: Set<OriginKind>
        get() = buildSet {
            if (filled(emule)) add(OriginKind.EMULE)
            if (filled(bittorrent)) add(OriginKind.BITTORRENT)
            if (filled(tools)) add(OriginKind.TOOLS)
            if (filled(protocols)) add(OriginKind.PROTOCOLS)
            if (isEmpty()) add(OriginKind.OWN)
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
    val counts: Counts get() = countsOf(features)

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
                    heading == "Résumé" -> rows.forEach { r ->
                        val code = Regex("^\\[(\\w+)]").find(r.getOrElse(0) { "" })?.groupValues?.get(1) ?: return@forEach
                        families += Family(code, r.getOrElse(1) { "" }, r.getOrElse(2) { "" }.toIntOrNull() ?: 0)
                    }
                    heading == "Fonctions écartées" -> rows.forEach { r ->
                        if (r.size >= 3) dropped += Dropped(r[0], r[1], r[2], r.getOrElse(3) { "" })
                    }
                    heading.startsWith("Origine non retrouvée") -> rows.forEach { r ->
                        if (r.size >= 2) notFound[r[0]] = r[1].split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    }
                    FAMILY.matches(heading) -> rows.forEach { r ->
                        if (r.size >= 11 && ID.matches(r[0])) {
                            features += Feature(r[0], heading, r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8], r[9], r[10])
                        }
                    }
                }
            }
            return Origins(families, features, dropped, notFound)
        }

        private val FAMILY = Regex("[A-Z]{1,4}")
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
    val shipped: Boolean
        get() {
            val r = fold(role)
            val u = fold(usage)
            return when {
                section.startsWith("1.") -> true
                section.startsWith("2.") -> "compile" in r && "outil" !in r
                section.startsWith("4.") && subsection.isEmpty() -> !(u.startsWith("tests") || "tests seulement" in u || u.startsWith("module ") ||
                    "outil" in u || "emulateur" in u || "fuzzing" in u || "profil de reference et des mesures" in u)
                else -> false
            }
        }

    internal val haystack: String by lazy { fold(listOf(section, subsection, name, linkText, version, licence, role, usage, coordinates).joinToString(" ")) }
}

class Projects(val projects: List<Project>) {
    val sections: List<String> get() = projects.map { it.section }.distinct()

    fun filter(query: String = "", section: String? = null): List<Project> {
        val words = fold(query).split(' ').filter { it.isNotBlank() }
        return projects.filter { p -> (section == null || p.section == section) && words.all { it in p.haystack } }
    }

    /** Components in the APK grouped by licence, licences sorted by name (DOC-16.12). */
    fun shippedByLicence(): Map<String, List<Project>> =
        projects.filter { it.shipped }.groupBy { it.licence.ifBlank { "à confirmer" } }.toSortedMap(String.CASE_INSENSITIVE_ORDER)

    companion object {
        fun parse(markdown: String): Projects {
            val out = mutableListOf<Project>()
            var section = ""
            var subsection = ""
            var header: List<String>? = null
            for (line in markdown.lines()) {
                when {
                    line.startsWith("## ") -> { section = line.removePrefix("## ").trim(); subsection = ""; header = null }
                    line.startsWith("### ") -> { subsection = line.removePrefix("### ").trim(); header = null }
                    line.startsWith("|") -> {
                        val cells = cells(line)
                        when {
                            header == null -> header = cells
                            cells.all { it.matches(Regex(":?-+:?")) } -> Unit
                            else -> out += project(section, subsection, header!!, cells)
                        }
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
            val linkCell = col("Lien")
            val link = Regex("\\[([^\\]]*)]\\(([^)\\s]+)\\)").find(linkCell)
            return Project(
                section = section,
                subsection = subsection,
                name = cells.getOrElse(0) { "" },
                link = link?.groupValues?.get(2)?.takeIf { it.startsWith("https://") },
                linkText = link?.groupValues?.get(1) ?: linkCell,
                version = col("Version"),
                licence = col("Licence"),
                role = col("Rôle"),
                usage = col("Ce que nous", "Utilisée par", "Ce qui", "Données"),
                coordinates = col("Coordonnées", "Identifiant"),
            )
        }
    }
}

/** Lower case, accents removed, Markdown marks dropped: how both lists are searched. */
fun fold(s: String): String =
    Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[*`]"), "")

/**
 * A Markdown cell as plain text for the screen (DOC-16.7): links keep their text, code and bold
 * marks go, « <br> » becomes a line break. The link targets stay available through [links].
 */
fun plain(cell: String): String =
    cell.replace(Regex("\\[([^\\]]*)]\\([^)\\s]+\\)"), "$1")
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace("**", "").replace("`", "").replace("\\|", "|").trim()

/** Every https link of a cell, as (text, address); other schemes are never offered (DOC-16.14). */
fun links(cell: String): List<Pair<String, String>> =
    Regex("\\[([^\\]]*)]\\(([^)\\s]+)\\)").findAll(cell)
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
        if (line.startsWith("## ")) { out += line.removePrefix("## ").trim() to mutableListOf(); inTable = false; continue }
        if (out.isEmpty()) continue
        if (line.startsWith("|")) {
            val c = cells(line)
            if (!inTable) { inTable = true; continue } // header row
            if (c.all { it.matches(Regex(":?-+:?")) }) continue
            out.last().second += c
        } else {
            inTable = false
        }
    }
    return out
}
