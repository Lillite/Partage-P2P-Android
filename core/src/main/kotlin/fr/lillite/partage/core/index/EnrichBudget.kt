package fr.lillite.partage.core.index

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * RS-104: the daily cap of the enrichment (each torrent asked shows the phone's address as
 * interested in it, to the trackers and peers asked): how many were asked today, when the queue was
 * last filled, and what the enrichment brought since it started (shown on the screen).
 */
class EnrichBudget(private val file: File, private val clock: () -> Long = System::currentTimeMillis) {
    @Serializable
    data class State(
        val day: Long = -1,
        val asked: Int = 0,
        val filledDay: Long = -1,
        /** Since the start: torrents asked, metadata asked (name only), sources found. */
        val askedTotal: Long = 0,
        val names: Long = 0,
        val sourced: Long = 0,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private var state: State = runCatching { json.decodeFromString<State>(file.readText()) }.getOrDefault(State())

    private fun today() = clock() / DAY_MS

    @Synchronized fun read(): State = state.let { if (it.day == today()) it else it.copy(day = today(), asked = 0) }

    /** What may still be asked today under [cap]. */
    @Synchronized fun left(cap: Int): Int = (cap - read().asked).coerceAtLeast(0)

    /** The queue is filled at most once a day. */
    @Synchronized fun fillDue(): Boolean = state.filledDay != today()

    @Synchronized fun filled() = save(read().copy(filledDay = today()))

    @Synchronized fun spent(asked: Int, names: Int, sourced: Int) {
        val s = read()
        save(s.copy(asked = s.asked + asked, askedTotal = s.askedTotal + asked, names = s.names + names, sourced = s.sourced + sourced))
    }

    private fun save(s: State) {
        state = s
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(State.serializer(), s))
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    private companion object {
        const val DAY_MS = 24 * 3_600_000L
    }
}
