package fr.lillite.partage.core

/**
 * One key per row, never twice the same (PN-32): a list on screen refuses two equal keys by
 * stopping the app, and a name, an address or an identifier received from a network may repeat.
 * The first row keeps its own key, the next ones get a number.
 */
fun <T> uniqueKeys(rows: List<T>, key: (T) -> String): List<String> {
    val seen = HashSet<String>(rows.size * 2)
    val repeats = HashMap<String, Int>()
    return rows.map { row ->
        val own = key(row)
        var shown = own
        while (!seen.add(shown)) {
            val n = (repeats[own] ?: 1) + 1
            repeats[own] = n
            shown = "$own\u0000$n"
        }
        shown
    }
}
