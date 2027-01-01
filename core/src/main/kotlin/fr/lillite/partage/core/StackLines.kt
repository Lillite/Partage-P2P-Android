package fr.lillite.partage.core

/**
 * Android's own log gives a stack trace one line at a time. Put back together, the trace is one
 * event, which a piece of the diagnostic file never cuts (JD-44).
 */
object StackLines {
    private const val CAUSE = "Caused by: "
    private val GOES_ON = listOf("at ", "... ", CAUSE, "Suppressed: ")

    /** The same lines, in the same order, a trace joined to the line that announces it. */
    fun group(lines: Sequence<String>): Sequence<String> = sequence {
        val event = StringBuilder()
        var some = false
        for (line in lines) {
            if (some && goesOn(line)) event.append('\n').append(line) else {
                if (some) yield(event.toString())
                event.setLength(0)
                event.append(line)
            }
            some = true
        }
        if (some) yield(event.toString())
    }

    /** « 12-31 08:00:00.000  123  456 E Tag     : \tat fr.lillite… »: what follows the first « : ». */
    private fun goesOn(line: String): Boolean {
        val start = line.indexOf(": ").let { if (it < 0) 0 else it + 2 }
        return trace(line, start) || trace(line, 0)
    }

    /** Only the tabs tell « at … » of a trace from a message that starts with « at »; a suppressed trace has two or more. */
    private fun trace(line: String, start: Int): Boolean {
        var i = start
        while (i < line.length && line[i] == '\t') i++
        return if (i == start) line.startsWith(CAUSE, i) else GOES_ON.any { line.startsWith(it, i) }
    }
}
