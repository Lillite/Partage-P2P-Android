package fr.lillite.partage.bittorrent.qbtapi

import fr.lillite.partage.bittorrent.AddOptions
import fr.lillite.partage.bittorrent.TorrentOrigin
import fr.lillite.partage.bittorrent.web.HttpError
import fr.lillite.partage.bittorrent.web.HttpRequest
import fr.lillite.partage.bittorrent.web.HttpResponse
import fr.lillite.partage.core.Journal
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * torrents/add (LE-19): links and .torrent files, with every option qBittorrent knows. The app's
 * own rules (exclusions, category folders, fake files of the lot 3a) apply as for any add.
 */
object QbtAdd {
    private const val TAG = "API qBittorrent"

    /** What Web API 2.14.0 answers: counts and the ids of the torrents added. */
    data class Result(val added: List<String>, val failed: Int)

    /** 200 with the counts; 409 when every torrent failed (Web API 2.14.0). Links are fetched at once: nothing is pending. */
    fun answer(ctx: QbtContext, r: HttpRequest): HttpResponse {
        val res = add(ctx, r)
        val body = buildJsonObject {
            put("success_count", res.added.size)
            put("pending_count", 0)
            put("failure_count", res.failed)
            put("added_torrent_ids", JsonArray(res.added.map { JsonPrimitive(it) }))
        }.toString()
        return HttpResponse.json(body, code = if (res.added.isEmpty()) 409 else 200)
    }

    fun add(ctx: QbtContext, r: HttpRequest): Result {
        val opts = options(ctx, r)
        val urls = r.params("urls").flatMap { it.split('\n') }.map { it.trim() }.filter { it.isNotEmpty() }
        val files = r.files.filter { it.bytes.isNotEmpty() }
        if (urls.isEmpty() && files.isEmpty()) throw HttpError(400, "ni urls ni torrents")
        val added = mutableListOf<String>()
        var failed = 0
        for (u in urls) {
            runCatching { addLink(ctx, u, opts, r) }.onSuccess { added += it }.onFailure {
                failed++
                Journal.w(TAG, "Ajout refusé : ${it.message}")
            }
        }
        for (f in files) {
            runCatching { addFile(ctx, f.bytes, opts, r) }.onSuccess { added += it }.onFailure {
                failed++
                Journal.w(TAG, "Fichier refusé : ${it.message}")
            }
        }
        return Result(added, failed)
    }

    private fun addLink(ctx: QbtContext, url: String, opts: AddOptions, r: HttpRequest): String {
        val id = runBlocking {
            when {
                url.startsWith("magnet:", ignoreCase = true) -> ctx.engine.addMagnet(url, opts).id

                url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> {
                    val bytes = ctx.engine.fetchTorrent(url)
                    ctx.engine.addTorrentBytesEx(bytes, layout(ctx, bytes, opts, r)).id
                }

                // a bare info-hash, as some clients send it
                url.matches(HEX) -> ctx.engine.addMagnet("magnet:?xt=urn:btih:$url", opts).id

                else -> throw IllegalArgumentException("lien non reconnu")
            }
        }
        return after(ctx, id, r)
    }

    private fun addFile(ctx: QbtContext, bytes: ByteArray, opts: AddOptions, r: HttpRequest): String {
        val id = runBlocking { ctx.engine.addTorrentBytesEx(bytes, layout(ctx, bytes, opts, r)).id }
        return after(ctx, id, r)
    }

    /** What the add itself does not take: the shown name, forced start, file priorities. Gives the qBittorrent hash. */
    private fun after(ctx: QbtContext, id: String, r: HttpRequest): String {
        r.param("rename")?.takeIf { it.isNotBlank() }?.let { ctx.engine.setDisplayName(id, it) }
        if (r.param("forced") == "true") ctx.engine.forceStart(id)
        r.param("filePriorities")?.takeIf { it.isNotBlank() }?.let { raw ->
            val wanted = raw.split(',').map { it.trim().toIntOrNull()?.let(QbtJson::priorityOf) }
            ctx.engine.detail(id)?.files?.sortedBy { it.index }?.let { files ->
                ctx.engine.setFilePriorities(id, files.mapIndexedNotNull { i, f -> wanted.getOrNull(i)?.let { f.index to it } }.toMap())
            }
        }
        return ctx.torrents().firstOrNull { it.id == id }?.qbtHash ?: id.take(40)
    }

    private fun options(ctx: QbtContext, r: HttpRequest): AddOptions {
        val category = r.param("category").orEmpty().trim()
        val auto = r.param("autoTMM")?.toBooleanStrictOrNull() ?: false
        val folder = ctx.engine.settings.organize.categoryFolders[category]?.takeIf { auto && it.isNotBlank() }
        val stopped = (r.param("stopped") ?: r.param("paused"))?.toBooleanStrictOrNull() ?: false
        return AddOptions(
            savePath = folder ?: r.param("savepath")?.takeIf { it.isNotBlank() }?.let { ctx.folder(it) },
            startPaused = stopped,
            sequential = r.param("sequentialDownload")?.toBooleanStrictOrNull() ?: false,
            // « seedMode » since Web API 2.16.0, « skip_checking » before
            skipHashCheck = (r.param("seedMode") ?: r.param("skip_checking"))?.toBooleanStrictOrNull() ?: false,
            topOfQueue = r.param("addToTopOfQueue")?.toBooleanStrictOrNull() ?: false,
            downloadLimit = r.param("dlLimit")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            uploadLimit = r.param("upLimit")?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
            category = category,
            tags = r.param("tags").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            origin = TorrentOrigin.WEB_UI,
            originDetail = "API qBittorrent",
            firstLast = r.param("firstLastPiecePrio")?.toBooleanStrictOrNull(),
            ratioTarget = r.param("ratioLimit")?.toFloatOrNull()?.takeIf { it > 0 },
            seedMinutes = r.param("seedingTimeLimit")?.toIntOrNull()?.takeIf { it > 0 },
        )
    }

    /**
     * contentLayout (LE-19): « Original » keeps the torrent's paths; « Subfolder » puts a single
     * file in a folder named after the torrent; « NoSubfolder » takes the files out of the root folder.
     */
    private fun layout(ctx: QbtContext, bytes: ByteArray, opts: AddOptions, r: HttpRequest): AddOptions {
        val mode = r.param("contentLayout") ?: return opts
        if (mode == "Original") return opts
        val p = runCatching { ctx.engine.preview(bytes) }.getOrNull() ?: return opts
        val files = p.files.filter { !it.padding }
        val renames = when (mode) {
            "Subfolder" -> if (files.size == 1 && '/' !in files[0].path) mapOf(files[0].index to "${p.name}/${files[0].path}") else emptyMap()
            "NoSubfolder" -> files.filter { '/' in it.path }.associate { it.index to it.path.substringAfter('/') }
            else -> emptyMap()
        }
        return if (renames.isEmpty()) opts else opts.copy(renames = renames)
    }

    private val HEX = Regex("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")
}
