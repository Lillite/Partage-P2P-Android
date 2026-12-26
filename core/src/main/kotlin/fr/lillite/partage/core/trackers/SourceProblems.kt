package fr.lillite.partage.core.trackers

/**
 * What the catalogue robot says about the lists after a run (ticket 82): the problems, which open
 * or feed the « Catalogue des trackers : une liste pose problème » issue, and the notes, written
 * in the report only.
 *
 * A list noted closed in [TrackerSources.Source.closed] that still fails is a note, not a problem:
 * it is kept, read every day, and its trackers stay in the catalogue. If it answers again with at
 * least one tracker, that is a problem, so that the note is taken off; an answer without any
 * tracker (an empty or parked page) stays a note.
 */
object SourceProblems {
    data class Outcome(val problems: List<String>, val notes: List<String>)

    fun of(
        sources: List<SourceStatus>,
        previousCounts: Map<String, Int>,
        usable: Int,
        closed: (String) -> String? = { TrackerSources.byId(it)?.closed },
    ): Outcome {
        val problems = ArrayList<String>()
        val notes = ArrayList<String>()
        sources.forEach { s ->
            val note = closed(s.id)
            when {
                !s.ok && note != null -> notes += "La liste ${s.id} est notée fermée ($note) : toujours injoignable (${s.error})."

                !s.ok -> problems += "La liste ${s.id} est injoignable (${s.error})."

                note != null && s.count == 0 -> notes += "La liste ${s.id} est notée fermée ($note) : elle répond, mais sans aucun tracker."

                note != null -> problems += "La liste ${s.id}, notée fermée ($note), répond de nouveau " +
                    "(${s.count} entrées) : retirer sa note « closed » dans TrackerSources.kt."
            }
            val before = previousCounts[s.id] ?: 0
            if (s.ok && before >= 10 && s.count * 2 < before) problems += "La liste ${s.id} a perdu plus de la moitié de ses entrées ($before → ${s.count})."
        }
        if (usable < 50) problems += "Seulement $usable trackers utilisables."
        return Outcome(problems, notes)
    }
}
