package fr.lillite.partage.search.media

import fr.lillite.partage.core.LangTitle
import fr.lillite.partage.core.TitleSource
import fr.lillite.partage.core.TitleVariants
import fr.lillite.partage.core.Work
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.normalize
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the collection of a work's titles has so far (OE-16, OE-27). */
data class TitleCollection(
    val titles: List<LangTitle>,
    val asked: List<String>,
    val answered: Set<String>,
    val errors: Map<String, String> = emptyMap(),
) {
    val done: Boolean get() = answered.size + errors.size >= asked.size

    /** Languages the titles are in, as far as the databases say (OE-27). */
    val languages: Int get() = titles.mapNotNull { it.lang?.lowercase()?.substringBefore('-')?.takeIf { l -> l.isNotEmpty() } }.distinct().size
}

/**
 * Gathers every title of a work from the databases that know it by one of its numbers (OE-16): all
 * at once, [TIMEOUT_MS] at most each, answers kept 24 hours. A database that fails or does not know
 * the work changes nothing for the others.
 */
class WorkTitles(private val now: () -> Long = System::currentTimeMillis) {
    private val cache = object : LinkedHashMap<String, Pair<Long, List<LangTitle>>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<LangTitle>>>) = size > 300
    }

    private fun cached(key: String): List<LangTitle>? = synchronized(cache) { cache[key]?.takeIf { now() - it.first < MediaSearch.TTL_MS }?.second }
    private fun keep(key: String, titles: List<LangTitle>) = synchronized(cache) { cache[key] = now() to titles }

    fun collect(work: Work, sources: List<TitleSource>): Flow<TitleCollection> = channelFlow {
        val asked = sources.map { it.name }
        val found = ArrayList<LangTitle>()
        val seen = HashSet<String>()
        fun add(list: List<LangTitle>) { for (t in list) { val k = TitleVariants.key(t.text.trim()); if (k.isNotEmpty() && seen.add(k)) found += t.copy(text = t.text.trim()) } }
        add(listOf(LangTitle(work.title)) + work.knownTitles())
        val answered = LinkedHashSet<String>()
        val errors = LinkedHashMap<String, String>()
        send(TitleCollection(found.toList(), asked, emptySet()))
        if (sources.isEmpty()) return@channelFlow
        val inbox = Channel<Pair<String, Result<List<LangTitle>>>>(Channel.UNLIMITED)
        coroutineScope {
            for (s in sources) {
                launch {
                    val key = s.name + "|" + work.kind + "|" + work.ids + "|" + normalize(work.title)
                    val r = cached(key)?.let { Result.success(it) } ?: runCatching {
                        withTimeoutOrNull(TIMEOUT_MS) { s.titles(work) } ?: throw java.io.IOException(Texts.get("search.titles.timeout", TIMEOUT_MS / 1000))
                    }.onSuccess { keep(key, it) }
                    inbox.send(s.name to r)
                }
            }
            repeat(sources.size) {
                val (name, r) = inbox.receive()
                r.onSuccess { answered += name; add(it) }.onFailure { errors[name] = it.message ?: it.toString() }
                send(TitleCollection(found.toList(), asked, answered.toSet(), errors.toMap()))
            }
        }
    }

    companion object {
        /** Longest wait for one database's titles (OE-16). */
        const val TIMEOUT_MS = 8_000L
    }
}
