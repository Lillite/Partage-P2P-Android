package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File

/** Last server that gave a high ID, and when (ms): tried first at the next start (CX-14); null [file]: in memory only. */
internal class LastHighServer(private val file: File?, private val now: () -> Long) {
    @Volatile private var read = false

    @Volatile private var value: Pair<String, Long>? = null

    /** Read on first use (the engine thread), not when the engine is built. */
    val last: Pair<String, Long>?
        get() {
            if (!read) {
                value = runCatching {
                    file?.takeIf { it.isFile }?.readText()?.trim()?.split('\t')?.takeIf { it.size == 2 }
                        ?.let { (id, at) -> at.toLongOrNull()?.let { id to it } }
                }.getOrNull()
                read = true
            }
            return value
        }

    fun remember(id: String) {
        val t = now()
        if (last?.first == id && t - (last?.second ?: 0) < 3_600_000L) return
        value = id to t
        read = true
        file?.let { f -> runCatching { f.writeTextAtomically("$id\t$t") }.onFailure { Journal.w("eMule serveur", "Dernier serveur non mémorisé : ${it.message}") } }
    }
}
