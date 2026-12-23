package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Format
import fr.lillite.partage.core.i18n.Texts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * File report (ED-77, "feedback" of the mods): a plain-text summary of a download to paste
 * in a forum or send to whoever shared the file. It carries the link, the progress, the
 * parts and the sources by software and country, but never a source's address or nickname:
 * the report is meant to be posted publicly.
 */
object FileReport {
    fun build(d: Ed2kDownload, info: Ed2kFileInfo?, sources: List<SourceInfo>, now: Long = System.currentTimeMillis()): String = buildString {
        val date = SimpleDateFormat("d MMM yyyy HH:mm", Locale.FRANCE)
        appendLine(Texts.get("ed2k.fileReport.rapportFichier", d.name))
        appendLine(Texts.get("ed2k.fileReport.tailleOctets", Format.size(d.size), d.size))
        info?.let {
            appendLine("Empreinte eD2k : ${it.md4}")
            it.aich?.let { a -> appendLine("AICH : $a") }
            appendLine("Lien : ${it.link}")
        }
        val pct = if (d.size > 0) d.done * 1000 / d.size / 10.0 else 0.0
        appendLine(
            "Progression : " + if (d.finished) Texts.get("ed2k.fileReport.termine") + (if (d.finishedAt > 0) Texts.get("ed2k.fileReport.text") + date.format(Date(d.finishedAt)) else "")
            else Texts.get("ed2k.fileReport.text2").format(Locale.FRANCE, pct, Format.size(d.done), Format.size(d.size)),
        )
        if (!d.finished) {
            appendLine(Texts.get("ed2k.fileReport.etat", d.status.label.lowercase()) + (d.error?.let { " ($it)" } ?: "") + " · ${Format.rate(d.downRate)}" +
                (d.etaSeconds?.let { " · reste ~${it / 3600} h ${(it % 3600) / 60} min" } ?: ""))
        }
        if (d.parts.isNotEmpty()) {
            val complete = d.parts.count { it.toInt() == 2 }
            val seen = d.availability.count { it > 0 }
            appendLine(Texts.get("ed2k.fileReport.partiesCompletesReparation", complete, d.parts.size, d.parts.count { it.toInt() == 3 }, seen))
            val missing = d.parts.indices.filter { d.parts[it].toInt() != 2 && d.availability.getOrElse(it) { 0 } == 0 }
            if (missing.isNotEmpty() && !d.finished) appendLine(Texts.get("ed2k.fileReport.partiesIntrouvablesInstant") + ranges(missing))
            appendLine("Barre : " + d.parts.joinToString("") { when (it.toInt()) { 2 -> "#"; 1 -> "+"; 3 -> "!"; else -> "." } })
        }
        appendLine(Texts.get("ed2k.fileReport.sourcesConnuesConnectees", sources.size, sources.count { it.connected }, sources.count { it.downRate > 0 }, sources.count { it.queueRank > 0 }) +
            (if (d.bestRank > 0) " (meilleur rang ${d.bestRank})" else ""))
        val complete = sources.count { it.parts != null && it.parts >= it.totalParts && it.totalParts > 0 }
        if (complete > 0) appendLine(Texts.get("ed2k.fileReport.sourcesCompletes", complete))
        val bySoft = sources.mapNotNull { it.software?.substringBefore(' ')?.takeIf { s -> s.isNotBlank() } }.groupingBy { it }.eachCount()
        if (bySoft.isNotEmpty()) appendLine("Logiciels : " + bySoft.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" })
        val byCountry = sources.mapNotNull { it.country }.groupingBy { it }.eachCount()
        if (byCountry.isNotEmpty()) appendLine("Pays : " + byCountry.entries.sortedByDescending { it.value }.take(10).joinToString(", ") { "${it.key} ${it.value}" })
        val origins = sources.flatMap { it.origins }.groupingBy { it }.eachCount()
        if (origins.isNotEmpty()) appendLine(Texts.get("ed2k.fileReport.trouvees") + origins.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key.label} ${it.value}" })
        appendLine(Texts.get("ed2k.fileReport.ajouteRapport", date.format(Date(d.added)), date.format(Date(now))))
        append(Texts.get("ed2k.fileReport.partageEmule"))
    }

    /** "1-3, 7, 9-10" (parts counted from 1, as eMule shows them). */
    fun ranges(idx: List<Int>): String {
        val out = ArrayList<String>()
        var i = 0
        while (i < idx.size) {
            var j = i
            while (j + 1 < idx.size && idx[j + 1] == idx[j] + 1) j++
            out += if (i == j) "${idx[i] + 1}" else "${idx[i] + 1}-${idx[j] + 1}"
            i = j + 1
        }
        return out.joinToString(", ")
    }
}
