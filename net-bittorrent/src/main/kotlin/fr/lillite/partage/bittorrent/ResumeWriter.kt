package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.TMP_PREFIX
import fr.lillite.partage.core.files.TMP_SUFFIX
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Writes the resume files of [dir] on a thread of its own, one at a time: waiting for the disk never
 * holds libtorrent's alerts nor the screen. A file is written aside, flushed, then swapped, so a kill
 * or a power cut leaves the old one or the new one, never half of it; the pieces it speaks of are
 * flushed before it. A write that fails (storage full) keeps the old file and is tried again by [retry].
 *
 * [lock] is held to queue, to forget and to swap, never while the disk is waited for.
 */
internal class ResumeWriter(private val dir: File, private val lock: Any, private val pieces: (ByteArray) -> List<File>) {
    private class Job(val id: String, val bytes: ByteArray, val replaces: Set<String>, val downloaded: Long, val sync: Boolean) {
        /** The torrent was removed while its file was being written. */
        var dropped = false
    }

    private val waiting = LinkedHashMap<String, Job>()
    private val failed = HashMap<String, Job>()
    private var current: Job? = null

    /** Bytes downloaded at the last write that flushed the pieces, and when: only newer files are flushed again. */
    private val flushed = ConcurrentHashMap<String, Pair<Long, Long>>()
    private val startedAt = System.currentTimeMillis()

    private val thread = ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "reprise-bt").apply { isDaemon = true }
    }

    /**
     * Queues the resume data of [id]; once written, the files of [replaces] (earlier ids of the same
     * torrent) go. [sync] false: not flushed (the app is closing: the system writes it after us).
     */
    fun put(id: String, bytes: ByteArray, replaces: Set<String>, downloaded: Long, sync: Boolean) = synchronized(lock) {
        waiting[id] = Job(id, bytes, replaces, downloaded, sync)
        failed.remove(id)
        thread.execute(::next)
    }

    /** What [id] had downloaded when it was restored: nothing of it needs a flush until that changes. */
    fun known(id: String, downloaded: Long) {
        flushed[id] = downloaded to startedAt
    }

    /** [ids] were removed: their files go, and no answer still on its way writes them again. */
    fun forget(ids: Collection<String>) = synchronized(lock) {
        ids.forEach {
            waiting.remove(it)
            failed.remove(it)
            flushed.remove(it)
            File(dir, "$it.resume").delete()
        }
        current?.let { if (it.id in ids) it.dropped = true }
    }

    /** The writes that failed are queued again. */
    fun retry() = synchronized(lock) {
        failed.values.toList().forEach { j ->
            waiting.putIfAbsent(j.id, j)
            thread.execute(::next)
        }
        failed.clear()
    }

    /** Waits until everything queued is written, until [deadline] (ms) at most. */
    fun await(deadline: Long) {
        while (synchronized(lock) { waiting.isNotEmpty() || current != null } && System.currentTimeMillis() < deadline) Thread.sleep(WAIT_MS)
    }

    private fun next() {
        val job = synchronized(lock) {
            val (id, j) = waiting.entries.firstOrNull() ?: return
            waiting.remove(id)
            j.also { current = it }
        }
        val error = runCatching { write(job) }.exceptionOrNull()
        synchronized(lock) {
            current = null
            if (error != null && !job.dropped && job.id !in waiting) failed[job.id] = job
        }
        if (error != null) Journal.w("BitTorrent", "Données de reprise de ${job.id} non écrites, l'ancien fichier est gardé", error)
    }

    private fun write(job: Job) {
        if (job.sync) flushPieces(job)
        dir.mkdirs()
        val tmp = File.createTempFile(TMP_PREFIX, TMP_SUFFIX, dir)
        try {
            FileOutputStream(tmp).use { out ->
                out.write(job.bytes)
                // a full storage may only say so here: the old file is kept then
                if (job.sync) out.fd.sync()
            }
            synchronized(lock) {
                if (job.dropped) return
                val target = File(dir, "${job.id}.resume")
                if (!tmp.renameTo(target)) throw java.io.IOException("$tmp → $target")
                job.replaces.forEach { File(dir, "$it.resume").delete() }
            }
        } finally {
            tmp.delete()
        }
    }

    /** The files changed since the last flush: a piece written down as ours is really on the disk. */
    private fun flushPieces(job: Job) {
        val (bytes, at) = flushed[job.id] ?: (0L to startedAt)
        if (job.downloaded == bytes) return
        val now = System.currentTimeMillis()
        runCatching {
            pieces(job.bytes).filter { it.lastModified() >= at - CLOCK_MARGIN_MS && it.isFile }
                .forEach { f -> FileChannel.open(f.toPath(), StandardOpenOption.READ).use { it.force(false) } }
        }.onFailure { Journal.d("BitTorrent", "Morceaux de ${job.id} non vidés sur le disque : ${it.message}") }
        flushed[job.id] = job.downloaded to now
    }

    private companion object {
        const val WAIT_MS = 10L

        /** FAT cards keep their times to the nearest 2 s. */
        const val CLOCK_MARGIN_MS = 3_000L
    }
}
