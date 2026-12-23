package fr.lillite.partage.irc

import fr.lillite.partage.search.irc.AutodlAnnounces
import fr.lillite.partage.search.irc.IrcAnnounceClient
import java.io.Closeable

/**
 * LF-21 and LF-22: runs one IRC listener per enabled source while [blocked] says nothing (the
 * kill switch, BitTorrent off), and hands each announce that passes the source's filters to
 * [add]. Each source keeps its last [LOG_LINES] lines (connected, announce added, announce left
 * out and why, errors), with every secret of the source replaced, so the log can be shown and copied.
 */
class IrcAnnounces(
    private val store: IrcAnnounceStore,
    private val blocked: () -> String?,
    private val add: (IrcFeed, AutodlAnnounces.Announce) -> Unit,
    private val journal: (String) -> Unit = {},
    private val client: (IrcFeed, AutodlAnnounces, (AutodlAnnounces.Announce) -> Unit, (String) -> Unit) -> Closeable = ::listener,
    private val clock: () -> Long = System::currentTimeMillis,
) : Closeable {
    data class Entry(val at: Long, val text: String)

    private class Running(val feed: IrcFeed, val client: Closeable)

    private val running = HashMap<String, Running>()
    private val logs = HashMap<String, ArrayDeque<Entry>>()

    /** Starts, stops or restarts the listeners to match the sources and [blocked]. Called on each change and every 15 s. */
    @Synchronized fun apply() {
        val why = blocked()
        val wanted = if (why != null) emptyMap() else store.feeds().filter { it.enabled && it.missing().isEmpty() }.associateBy { it.id }
        running.entries.removeAll { (id, r) ->
            val gone = wanted[id] != r.feed
            if (gone) {
                runCatching { r.client.close() }
                log(r.feed, if (why != null) "Arrêté : $why" else "Arrêté")
            }
            gone
        }
        wanted.values.filter { it.id !in running }.forEach(::start)
    }

    private fun start(feed: IrcFeed) {
        val tracker = feed.tracker().getOrElse {
            log(feed, "Définition illisible : ${it.message}")
            return
        }
        val parser = AutodlAnnounces(tracker, feed.options)
        val filter = feed.filter()
        val c = client(feed, parser, { a ->
            when {
                !filter.accepts(a) -> log(feed, "Écartée par les filtres : ${a.torrentName}")

                !feed.autoAdd -> log(feed, "Annonce (ajout automatique coupé) : ${a.torrentName}")

                else -> runCatching { add(feed, a) }
                    .onSuccess { log(feed, "Ajoutée : ${a.torrentName}") }
                    .onFailure { log(feed, "Pas ajoutée : ${a.torrentName} : ${it.message ?: it.javaClass.simpleName}") }
            }
        }) { log(feed, it) }
        running[feed.id] = Running(feed, c)
        log(feed, "Démarrage vers ${feed.host}:${feed.port}")
    }

    /** The last lines of [id], oldest first. */
    @Synchronized fun log(id: String): List<Entry> = logs[id]?.toList().orEmpty()

    @Synchronized fun isRunning(id: String): Boolean = id in running

    @Synchronized fun state(id: String): IrcAnnounceClient.State? = (running[id]?.client as? IrcAnnounceClient)?.state

    @Synchronized private fun log(feed: IrcFeed, text: String) {
        val clean = scrub(feed, text)
        logs.getOrPut(feed.id) { ArrayDeque() }.apply {
            addLast(Entry(clock(), clean))
            while (size > LOG_LINES) removeFirst()
        }
        journal("${feed.title()} : $clean")
    }

    @Synchronized override fun close() {
        running.values.forEach { runCatching { it.client.close() } }
        running.clear()
    }

    companion object {
        const val LOG_LINES = 200

        /** Every secret of [feed] taken out of [text] (an error can quote an address with its key). */
        fun scrub(feed: IrcFeed, text: String): String {
            val secrets = (feed.options.values + feed.nickServPassword + feed.serverPassword).filter { it.length >= MIN_SECRET }
            return secrets.sortedByDescending { it.length }.fold(text) { t, s -> t.replace(s, "•••") }
        }

        private const val MIN_SECRET = 4

        private fun listener(feed: IrcFeed, parser: AutodlAnnounces, on: (AutodlAnnounces.Announce) -> Unit, log: (String) -> Unit): Closeable =
            IrcAnnounceClient(feed.config(), parser, on, log).also { it.start() }
    }
}
