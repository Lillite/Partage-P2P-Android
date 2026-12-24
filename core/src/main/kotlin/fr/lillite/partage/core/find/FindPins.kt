package fr.lillite.partage.core.find

/**
 * Cahier OA, lot 7 (OA-70, OA-71): the pages and settings the user pinned, and those opened last.
 * Both are lines of the universal search ([FindEntry]), so a tap opens them exactly as a result
 * does, and a page that moves (the register) is shown at its new place: only its id is kept to
 * open it; its place is read again from the index when it is shown.
 */
object FindPins {
    /** OA-70: the kinds that can be pinned: pages, tools, networks and settings. */
    val PINNABLE = setOf(FindKind.PAGE, FindKind.TOOL, FindKind.NETWORK, FindKind.SETTING)

    /** OA-71: the pages and settings opened last that are kept. */
    const val RECENT_MAX = 8

    /** At most this many pins (a list to scroll, never a limit met in practice). */
    const val PIN_MAX = 100

    private const val SEP = '\t'
    private val BREAKS = Regex("""[\t\r\n]+""")

    /** One line of the file: id, kind, title and place, none holding a tab or a line break. */
    fun encode(e: FindEntry): String = listOf(e.id, e.kind.name, e.title, e.path.joinToString(" › "))
        .joinToString(SEP.toString()) { it.replace(BREAKS, " ") }

    /** The entry of a line, or null for a line damaged or of a kind that can no longer be pinned. */
    fun decode(line: String): FindEntry? {
        val f = line.split(SEP)
        if (f.size < 4 || f[0].isBlank()) return null
        val kind = FindKind.entries.firstOrNull { it.name == f[1] }?.takeIf { it in PINNABLE } ?: return null
        return FindEntry(f[0], kind, f[2], f[3].split(" › ").filter { it.isNotEmpty() })
    }

    /** [e] first, without its older copy, at most [max]. */
    fun pushFront(list: List<FindEntry>, e: FindEntry, max: Int): List<FindEntry> = (listOf(e) + list.filter { it.id != e.id }).take(max)

    /** [e] pinned (at the end) or unpinned. */
    fun toggle(list: List<FindEntry>, e: FindEntry): List<FindEntry> =
        if (list.any { it.id == e.id }) list.filter { it.id != e.id } else (list + e).take(PIN_MAX)

    /** The pin [id] moved by [by] places (negative: up), kept inside the list. */
    fun move(list: List<FindEntry>, id: String, by: Int): List<FindEntry> {
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return list
        val to = (i + by).coerceIn(0, list.size - 1)
        if (to == i) return list
        return list.toMutableList().apply { add(to, removeAt(i)) }
    }

    /** OA-71: the entries with the place [now] gives today (the register moved a page), the others as kept. */
    fun current(list: List<FindEntry>, now: (String) -> FindEntry?): List<FindEntry> =
        list.map { e -> now(e.id)?.let { n -> e.copy(id = n.id, title = n.title, path = n.path, kind = n.kind.takeIf { it in PINNABLE } ?: e.kind) } ?: e }
            .distinctBy { it.id }
}

/** A list of [FindEntry] kept in a private file of the app (the pins, the recent pages), at most [max]. */
class FindEntryList(private val file: java.io.File?, private val max: Int) {
    private val _items = kotlinx.coroutines.flow.MutableStateFlow(load())
    val items: kotlinx.coroutines.flow.StateFlow<List<FindEntry>> get() = _items

    fun pushFront(e: FindEntry) = change { FindPins.pushFront(it, e, max) }

    fun toggle(e: FindEntry) = change { FindPins.toggle(it, e).take(max) }

    fun move(id: String, by: Int) = change { FindPins.move(it, id, by) }

    fun remove(id: String) = change { l -> l.filter { it.id != id } }

    fun clear() = change { emptyList() }

    private fun change(f: (List<FindEntry>) -> List<FindEntry>) = synchronized(this) {
        val next = f(_items.value)
        if (next == _items.value) return@synchronized
        _items.value = next
        val out = file ?: return@synchronized
        runCatching { fr.lillite.partage.core.security.PrivateStore.writeText(out, next.joinToString("") { FindPins.encode(it) + "\n" }) }
            .onFailure { fr.lillite.partage.core.Journal.w("Recherche", "Liste non enregistrée (${out.name}) : ${it.message}") }
    }

    private fun load(): List<FindEntry> = runCatching {
        file?.takeIf { it.exists() }?.let { fr.lillite.partage.core.security.PrivateStore.readLines(it) }.orEmpty().mapNotNull { FindPins.decode(it) }
    }.getOrDefault(emptyList()).distinctBy { it.id }.take(max)
}
