package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.CreateRequest
import fr.lillite.partage.bittorrent.TorrentEngine
import fr.lillite.partage.bittorrent.TorrentVersion
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.files.writeBytesAtomically
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * torrentcreator/ of the qBittorrent Web API 2.10+ (LE-23): tasks made by the app's own creator
 * (lot 1), one at a time like qBittorrent's queue, kept until deleted.
 */
class QbtCreator(
    private val engine: TorrentEngine,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The source, and the .torrent written, must be outside the app's own data ([QbtPaths]). */
    private val checkPath: (String) -> String = { it },
) {
    private class Task(val id: String, val req: CreateRequest, val seed: Boolean, val out: File?, val added: Long) {
        @Volatile var started = 0L

        @Volatile var finished = 0L

        @Volatile var done = 0

        @Volatile var total = 0

        @Volatile var error: String? = null

        @Volatile var bytes: ByteArray? = null

        @Volatile var cancelled = false

        var job: Job? = null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("BitTorrent"))
    private val one = Semaphore(1)
    private val tasks = ConcurrentHashMap<String, Task>()

    /** Stops every creation still running (the server closes). */
    fun close() = scope.cancel()

    fun add(r: HttpRequest): String {
        val source = File(checkPath(r.param("sourcePath")?.takeIf { it.isNotBlank() } ?: bad(400, "sourcePath manquant")))
        if (!source.exists()) bad(400, "Source introuvable")
        if (tasks.size >= MAX_TASKS) bad(409, "Trop de tâches")
        fun list(key: String) = r.param(key).orEmpty().split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        val req = CreateRequest(
            source = source,
            // qBittorrent: an empty line starts a new tier
            trackers = r.param("trackers").orEmpty().split("\n\n", "||").map { tier -> tier.split('|', '\n').map { it.trim() }.filter { it.isNotEmpty() } }.filter { it.isNotEmpty() },
            webSeeds = list("urlSeeds"),
            comment = r.param("comment").orEmpty(),
            isPrivate = r.param("private") == "true",
            version = when (r.param("format")) {
                "v1" -> TorrentVersion.V1
                "v2" -> TorrentVersion.V2
                else -> TorrentVersion.HYBRID
            },
            pieceSize = r.param("pieceSize")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            sourceTag = r.param("source").orEmpty(),
            canonicalFiles = r.param("optimizeAlignment") == "true",
            addPublicTrackers = false,
        )
        val out = r.param("torrentFilePath")?.takeIf { it.isNotBlank() }?.let { File(checkPath(it)) }
        val task = Task(UUID.randomUUID().toString(), req, r.param("startSeeding") == "true", out, clock())
        tasks[task.id] = task
        task.job = scope.launch { one.withPermit { run(task) } }
        return task.id
    }

    private suspend fun run(t: Task) {
        if (t.cancelled) return
        t.started = clock()
        runCatching {
            engine.createTorrent(t.req, t.seed, cancelled = { t.cancelled }) { d, n ->
                t.done = d
                t.total = n
            }
        }.onSuccess { b ->
            t.bytes = b
            t.out?.let { f -> runCatching { f.writeBytesAtomically(b) }.onFailure { t.error = "Écriture impossible : ${it.message}" } }
        }.onFailure { t.error = it.message ?: it.javaClass.simpleName }
        t.finished = clock()
    }

    fun status(id: String?): JsonArray = JsonArray(
        tasks.values.filter { id == null || it.id == id }.sortedBy { it.added }.map { t ->
            buildJsonObject {
                put("taskID", t.id)
                put("sourcePath", t.req.source.absolutePath)
                put("pieceSize", t.req.pieceSize)
                put("private", t.req.isPrivate)
                put("format", t.req.version.name.lowercase())
                put("timeAdded", t.added / 1000)
                if (t.started > 0) put("timeStarted", t.started / 1000)
                if (t.finished > 0) put("timeFinished", t.finished / 1000)
                put("status", stateOf(t))
                put("progress", if (t.total > 0) t.done * 100 / t.total else 0)
                t.error?.let { put("errorMessage", it) }
            }
        },
    )

    private fun stateOf(t: Task) = when {
        t.error != null -> "Failed"
        t.bytes != null -> "Finished"
        t.started > 0 -> "Running"
        else -> "Queued"
    }

    fun file(id: String): ByteArray {
        val t = tasks[id] ?: throw HttpError(404, "Tâche introuvable")
        return t.bytes ?: throw HttpError(409, "Torrent pas encore prêt")
    }

    fun delete(id: String) {
        val t = tasks.remove(id) ?: throw HttpError(404, "Tâche introuvable")
        t.cancelled = true
        t.job?.cancel()
    }

    private fun bad(code: Int, msg: String): Nothing = throw HttpError(code, msg)

    private companion object {
        const val MAX_TASKS = 100
    }
}
