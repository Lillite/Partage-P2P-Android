package fr.lillite.partage.ed2k

import java.util.concurrent.ConcurrentHashMap

/**
 * ED-97: can this download be finished? As eMule's "last seen complete": the last time every part of
 * the file was here or at a source that answered within the hour. Each file is looked at once a minute:
 * the sources of a big file are many, and their parts change slowly.
 */
internal class SeenComplete(private val now: () -> Long = System::currentTimeMillis) {
    private class Look(val at: Long, val whole: Boolean)

    private val looks = ConcurrentHashMap<String, Look>()

    /** True when every part of [id] can be had now; [everyPart] is asked with the oldest answer that still counts. */
    fun now(id: String, everyPart: (since: Long) -> Boolean): Boolean {
        val t = now()
        looks[id]?.takeIf { t - it.at in 0 until EVERY_MS }?.let { return it.whole }
        return everyPart(t - ANSWER_MS).also { looks[id] = Look(t, it) }
    }

    private val saved = ConcurrentHashMap<String, Long>()

    /** True when the date of [id] is to be written now: once an hour, every other change stays in memory. */
    fun toSave(id: String): Boolean {
        val t = now()
        if (saved[id]?.let { t - it in 0 until SAVE_MS } == true) return false
        saved[id] = t
        return true
    }

    fun keep(ids: Set<String>) {
        looks.keys.retainAll(ids)
        saved.keys.retainAll(ids)
    }

    private companion object {
        const val EVERY_MS = 60_000L

        /** eMule asks a source again every 29 minutes: an hour leaves room for one answer missed. */
        const val ANSWER_MS = 3_600_000L
        const val SAVE_MS = 3_600_000L
    }
}
