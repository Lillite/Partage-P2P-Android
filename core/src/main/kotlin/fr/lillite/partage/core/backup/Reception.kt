package fr.lillite.partage.core.backup

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.i18n.Texts
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * PN-25: the files of a passage, received through the cuts of the Wi-Fi. A cut is waited out, and a
 * file goes on where it stopped, in this passage or in a later one ([kept]). A file that changed on the
 * other phone meanwhile (its downloads went on) is compared block by block: only what differs comes again.
 */
class Reception(
    private val client: Handover.Client,
    private val kept: KeptParts,
    /** Without a byte for that long, the passage stops: a little less than the offer of the other phone lasts. */
    private val patienceMs: Long = 14 * 60_000L,
    /** The same, when the other phone is there but its offer is closed. */
    private val closedMs: Long = 60_000L,
    /** The same, when the other phone never answered: a wrong Wi-Fi, an old code. */
    private val firstMs: Long = 30_000L,
    /** What a power cut may have lost at the end of a file: received again after a new start. */
    private val unsure: Long = 2 * Blocks.SYNC,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    /** Bytes received, for the progress on screen; and whether the other phone is out of reach now. */
    @Volatile var onBytes: (Int) -> Unit = {}

    @Volatile var onWaiting: (Boolean) -> Unit = {}

    @Volatile var stopped = false
        private set

    /** Grows with each byte received and each group of blocks compared. */
    private var advance = 0L

    /** The user stops: what came stays for a later passage. */
    fun stop() {
        stopped = true
        client.end()
    }

    class Stopped : Exception(Texts.get("handover.stopped"))

    private fun count(n: Int) {
        if (stopped) throw Stopped()
        advance += n
        onWaiting(false)
        onBytes(n)
    }

    /** Receives [item] whole into the file noted for it in [kept]. */
    fun fetch(item: Handover.Item, index: Int) {
        val part = checkNotNull(kept[item.name])
        val file = part.file
        val changed = item.stamp == 0L || part.stamp != item.stamp || part.size != item.size
        if (part.whole && !changed && file.length() == item.size) return
        if (kept.unsure(item.name) && !changed) cut(file, file.length() - unsure)
        cut(file, item.size)
        // what was here before is compared, never what comes now
        val before = if (changed || part.whole) file.length() else 0L
        var same = 0L
        again {
            while (same < before) same = compare(item, index, file, same)
            append(item, index, file)
        }
        kept.put(part.copy(size = item.size, stamp = item.stamp, whole = true))
    }

    /** Receives [item] in one go into [target]: a big part of the backup, or a file of an earlier version. Cut, it starts again. */
    fun fetchWhole(item: Handover.Item, index: Int, target: File) {
        again {
            client.fetchToFile(item, index, target) {
                if (stopped) throw Stopped()
                onWaiting(false)
            }
        }
    }

    private fun cut(file: File, length: Long) {
        if (file.length() > length.coerceAtLeast(0)) RandomAccessFile(file, "rw").use { it.setLength(length.coerceAtLeast(0)) }
    }

    /** Makes the next blocks those of the other phone; gives where they end. */
    private fun compare(item: Handover.Item, index: Int, file: File, from: Long): Long {
        if (stopped) throw Stopped()
        // the block cut at the end of the file comes whole, no other after it
        val length = minOf(Blocks.WINDOW, item.size - from, Blocks.count(file.length() - from) * Blocks.SIZE)
        val theirs = client.hashes(item, index, from, length)
        Blocks.different(file, from, length, theirs).forEach { (at, size) ->
            Blocks.Writer(file, at, ::count).use { out ->
                client.piece(item, index, at, size, out)
                out.sync()
            }
        }
        advance++
        return from + length
    }

    private fun append(item: Handover.Item, index: Int, file: File) {
        val at = file.length()
        Blocks.Writer(file, at, ::count).use { out ->
            // nothing left to come: asked too, the other phone counts what is sent
            client.piece(item, index, at, item.size - at, out)
            out.sync()
        }
    }

    /** [work], tried again while the network is cut. */
    fun <T> again(work: () -> T): T {
        var since = now()
        var refused: Long? = null
        var before = advance
        var useless = 0
        var pause = FIRST_PAUSE_MS
        while (true) {
            val answers = client.answered
            val failure = attempt(work).let { r -> r.exceptionOrNull() as IOException? ?: return r.getOrThrow() }
            if (advance != before) {
                before = advance
                since = now()
                useless = 0
                pause = FIRST_PAUSE_MS
            } else if (client.answered != answers) {
                useless++
            }
            // the other phone answers, then gives nothing: its file does not read
            refused = if (closed(failure)) refused ?: now() else null
            val closedLong = refused != null && now() - refused >= closedMs
            val patience = if (client.answered == 0) minOf(firstMs, patienceMs) else patienceMs
            if (useless >= USELESS || closedLong || now() - since >= patience) throw failure
            if (pause == SAID_PAUSE_MS) Journal.i("Passage", "Coupure : reprise dès que l'autre téléphone répond (${failure.message})")
            onWaiting(true)
            sleep(pause)
            pause = minOf(pause * 2, LAST_PAUSE_MS)
        }
    }

    /** What [work] gives, or a failure the network may explain; any other goes up. */
    private fun <T> attempt(work: () -> T): Result<T> {
        if (stopped) throw Stopped()
        return try {
            Result.success(work().also { onWaiting(false) })
        } catch (e: IOException) {
            if (e is StorageFailure) throw e.cause
            Result.failure(e)
        }
    }

    /** The other phone refuses the connection: on the network, without an offer. */
    private fun closed(e: IOException) = e is java.net.ConnectException && "refused" in e.message.orEmpty().lowercase()

    private companion object {
        const val USELESS = 5
        const val FIRST_PAUSE_MS = 500L
        const val SAID_PAUSE_MS = 2_000L
        const val LAST_PAUSE_MS = 4_000L
    }
}
