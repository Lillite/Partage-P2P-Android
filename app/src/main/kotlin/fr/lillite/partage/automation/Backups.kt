package fr.lillite.partage.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.net.toUri
import fr.lillite.partage.Engines
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.Prefs
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.BackupRotation
import fr.lillite.partage.core.feed.FeedStore
import fr.lillite.partage.core.security.PrivateStore
import fr.lillite.partage.files.openToReplace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * The complete backup (CF-63), the scheduled one (CF-64), and what moving to a new phone
 * (CF-65) carries: settings with their secrets, eMule (identity, friends, credits, known files,
 * servers), torrents and their resume data, conversations, notes, histories, saved searches,
 * wishes, feeds, sites and their keys, seedboxes. Downloaded files are not in it (they stay in
 * the phone's storage); moving to a new phone adds the transfers in progress.
 *
 * Parts: « reglages.json »; « fichiers/<chemin> » as on disk; « prives/<chemin> » files sealed
 * by the app's data key (stored opened); « scelles/<chemin> » files sealed by their own
 * Keystore key (stored opened); « emule-identite.txt »; « secrets/… » kept by their own store.
 */
object Backups {
    private const val TAG = "Sauvegarde"

    /** Files sealed as a whole with their own Keystore key (path under filesDir → key alias). */
    private val SEALED = mapOf(
        "cardigann/cles.bin" to "partage-cles-sites",
        "acces-sites.bin" to "partage-acces-sites",
        "medias/cles-medias.bin" to "partage-cles-medias",
        "rss-cles.bin" to "partage-flux-prives",
        "webui-totp.bin" to "partage-webui-totp",
        // LE-47, LE-49: the bot token and the mail application password
        "notify-secrets.bin" to "partage-notify-secrets",
        // only the passwords' hashes and the API keys: a restored phone keeps its web interface
        "webui-secrets.bin" to "partage-webui-secrets",
        "commande-code.bin" to "partage-commande",
        fr.lillite.partage.mutable.MutableKey.FILE to fr.lillite.partage.mutable.MutableKey.ALIAS,
        // LF-20: the chat's identities, nicknames, rooms and blocked authors
        "chat-biglybt.bin" to "partage-chat-biglybt", "irc-annonces.bin" to "partage-irc-annonces",
        // LH-9: the Tribler identity, so that a restored phone is the same peer for Tribler
        "tribler-cle.bin" to "partage-tribler",
    )

    /** Not saved: downloads, logs, crash reports, the I2P router, caches, the eMule key (its own part), the seedboxes (their own part). */
    private val SKIP_DIRS = setOf("telechargements", "journal", "plantages", "i2pd", "passage", "cache")
    private val SKIP_FILES = setOf("ed2k/cryptkey.dat", "ed2k/cryptkey.sealed", "seedbox.json", "webui-totp.bin.tmp", "sauvegarde-mdp.bin")

    /** In these folders, only the top-level files (definitions and databases are downloaded again). */
    private val TOP_ONLY = setOf("cardigann", "medias")
    private const val MAX_FILE = 16L * 1024 * 1024

    /**
     * RS-71: the SQLite index is never copied from its live files (a copy taken while it writes
     * is not consistent, and it often passes [MAX_FILE]); a consistent copy made by the index
     * itself goes in [INDEX_PART], compressed, when it fits in [MAX_INDEX_MIB].
     */
    internal val INDEX_FILES = Regex("""bittorrent/dht-index\.db(-wal|-shm|-journal)?""")
    const val INDEX_PART = "index/index-torrents.db.gz"

    /**
     * PF-E7: the same for the base of the Flux, never copied from its live files; while the Flux is
     * kept there, its log of an earlier version (kept a few days after its conversion) is not saved
     * either: a consistent copy written as such a log goes in [FLUX_PART], compressed, when it fits
     * in [MAX_FLUX_MIB]. Put back, it is merged into the base at the next start (nothing lost).
     */
    internal val FLUX_FILES = Regex("""flux\.(db(-wal|-shm|-journal|\.tmp.*|\.echec)?|repli\.jsonl.*)""")
    const val FLUX_PART = "flux/flux.jsonl.gz"
    const val MAX_FLUX_MIB = 32
    private const val FLUX_LOG = "flux.jsonl"
    private val FLUX_LOGS = setOf(FLUX_LOG, FLUX_LOG + FeedStore.KNOWN_SUFFIX)
    private val FLUX_FALLBACKS = setOf("flux.repli.jsonl", "flux.repli.jsonl" + FeedStore.KNOWN_SUFFIX)
    const val MAX_INDEX_MIB = 64
    private const val SKIP_RATIO = 8

    fun collect(context: Context, engines: Engines, prefs: Prefs): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        out["reglages.json"] = prefs.toJson(prefs.settings.value).toString().toByteArray()
        val root = context.filesDir
        fun walk(dir: File, rel: String, depth: Int) {
            val list = dir.listFiles() ?: return
            for (f in list) {
                val path = if (rel.isEmpty()) f.name else "$rel/${f.name}"
                if (f.isDirectory) {
                    if (depth == 0 && f.name in SKIP_DIRS) continue
                    if (rel.isNotEmpty() && rel.substringBefore('/') in TOP_ONLY) continue
                    if (depth < 8) walk(f, path, depth + 1)
                    continue
                }
                val ownCopy = INDEX_FILES.matches(path) || FLUX_FILES.matches(path)
                if (path in SKIP_FILES || f.length() > MAX_FILE || ownCopy) continue
                if (f.name.endsWith(".tmp") || f.name.contains(".illisible") || f.name.endsWith(".passage")) continue
                runCatching {
                    val alias = SEALED[path]
                    when {
                        alias != null -> out["scelles/$path"] = KeystoreSealer(alias).open(f.readBytes())
                        PrivateStore.isSealed(f) -> PrivateStore.readBytes(f)?.let { out["prives/$path"] = it }
                        else -> out["fichiers/$path"] = f.readBytes()
                    }
                }.onFailure { Journal.w(TAG, "Fichier non sauvegardé : $path (${it.javaClass.simpleName})") }
            }
        }
        walk(root, "", 0)
        fluxParts(context, engines, out)
        runCatching { indexPart(context, engines)?.let { out[INDEX_PART] = it } }.onFailure { Journal.w(TAG, "Index des torrents non sauvegardé", it) }
        runCatching { out["emule-identite.txt"] = engines.ed2k.exportIdentity().toByteArray() }
        runCatching {
            val arr = org.json.JSONArray()
            fr.lillite.partage.SeedboxStore.shared(context).list.value.forEach { b ->
                arr.put(org.json.JSONObject().put("id", b.id).put("name", b.name).put("kind", b.kind.name).put("url", b.url)
                    .put("username", b.username).put("secret", b.secret).put("folder", b.defaults.folder).put("label", b.defaults.label)
                    .put("paused", b.defaults.paused).put("sequential", b.defaults.sequential)
                    .put("pin", b.certPin).put("notify", b.notifyFinished))
            }
            if (arr.length() > 0) out["secrets/seedbox.json"] = arr.toString().toByteArray()
        }
        runCatching { engines.fileKeys.virusTotal?.let { out["secrets/virustotal.txt"] = it.toByteArray() } }
        return out
    }

    /** PF-E7: the Flux kept in its base, saved as a log of an earlier version (see [FLUX_FILES]). */
    private fun fluxParts(context: Context, engines: Engines, out: MutableMap<String, ByteArray>) {
        val store = engines.flux.store
        val root = context.filesDir
        if (!store.onDisk) {
            if (!File(root, "flux.db").exists()) return
            // the base did not open this time: what came meanwhile is in its fallback log, saved as it
            // is (merged into the base at the next start), never the log of an earlier version
            FLUX_LOGS.forEach { out.remove("fichiers/$it") }
            FLUX_FALLBACKS.map { File(root, it) }.filter { it.isFile && it.length() <= MAX_FILE }
                .forEach { f -> runCatching { out["fichiers/${f.name}"] = f.readBytes() } }
            return
        }
        FLUX_LOGS.forEach { out.remove("fichiers/$it") }
        val tmp = File(context.cacheDir, "sauvegarde-$FLUX_LOG")
        val known = File(tmp.path + FeedStore.KNOWN_SUFFIX)
        val limit = MAX_FLUX_MIB * 1024L * 1024
        try {
            // the copy written whole first (about the size of the base, never more): no room, no copy
            if (roomIn(context, context.cacheDir) < store.diskBytes + limit) {
                Journal.i(TAG, "Flux non sauvegardé : pas assez de place pour sa copie (${store.diskBytes / 1_048_576} Mio)")
                return
            }
            val parts = if (store.exportLog(tmp, Long.MAX_VALUE)) {
                gzipAtMost(tmp, limit)?.let { log -> gzipAtMost(known, limit)?.let { log to it } }
            } else {
                null
            }
            if (parts != null) {
                out[FLUX_PART] = parts.first
                out[FLUX_PART.removeSuffix(".gz") + FeedStore.KNOWN_SUFFIX + ".gz"] = parts.second
            } else {
                Journal.i(TAG, "Flux trop gros pour la sauvegarde (${store.size} éléments, plus de $MAX_FLUX_MIB Mio compressé) : gardé sur le téléphone")
            }
        } catch (e: java.io.IOException) {
            Journal.w(TAG, "Flux non sauvegardé", e)
        } finally {
            tmp.delete()
            known.delete()
        }
    }

    /** The room a copy may take in [dir], the caches Android may clear for it counted. */
    private fun roomIn(context: Context, dir: File): Long = runCatching {
        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(dir))
    }.getOrDefault(dir.usableSpace)

    /** PF-E7: a part of [FLUX_PART] put back as the log next to the base, uncompressed as it is read. */
    private fun restoreFlux(root: File, name: String, bytes: ByteArray) {
        val f = File(root, name.removePrefix("flux/").removeSuffix(".gz"))
        val tmp = File(f.path + ".restauration")
        java.util.zip.GZIPInputStream(bytes.inputStream()).use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(f)) {
            f.delete()
            check(tmp.renameTo(f)) { "Flux non remis en place" }
        }
    }

    /**
     * RS-71: the index as a consistent SQLite copy, compressed; null when the index is kept in
     * memory (its file is then saved as any other) or the copy passes [MAX_INDEX_MIB] compressed.
     */
    private fun indexPart(context: Context, engines: Engines): ByteArray? {
        val index = engines.torrent.dhtIndex
        if (!index.engine.startsWith("SQLite")) return null
        // far too big to fit compressed (an index compresses about 3 times, its search tables left out):
        // no full copy written to the cache only to find it out
        if (index.diskBytes > MAX_INDEX_MIB * 1024L * 1024 * SKIP_RATIO) {
            Journal.i(TAG, "Index des torrents trop gros pour la sauvegarde (${index.diskBytes / 1_048_576} Mio) : à exporter depuis sa page")
            return null
        }
        val tmp = File(context.cacheDir, "sauvegarde-index.db")
        try {
            // the user's own backup: their own torrents too (the list of them is restored with it)
            index.exportTo(tmp, withOwn = true)
            return gzipAtMost(tmp, MAX_INDEX_MIB * 1024L * 1024).also {
                if (it == null) Journal.i(TAG, "Index des torrents trop gros pour la sauvegarde (plus de $MAX_INDEX_MIB Mio compressé) : à exporter depuis sa page")
            }
        } finally { tmp.delete() }
    }

    /** [file] compressed (gzip), or null as soon as it passes [limit] bytes compressed. */
    private fun gzipAtMost(file: File, limit: Long): ByteArray? {
        // sized once for the expected result: no doubling of a large buffer while it grows
        val buf = java.io.ByteArrayOutputStream(minOf(file.length() / 3, limit).toInt().coerceAtLeast(1 shl 16))
        var fits = true
        java.util.zip.GZIPOutputStream(buf).use { gz ->
            file.inputStream().use { input ->
                val chunk = ByteArray(1 shl 16)
                var n = input.read(chunk)
                while (n >= 0 && fits) {
                    gz.write(chunk, 0, n)
                    fits = buf.size() <= limit
                    n = input.read(chunk)
                }
            }
        }
        return if (fits && buf.size() <= limit) buf.toByteArray() else null
    }

    /** RS-71: puts the saved index back, merged into the index of this phone (nothing it holds is lost). */
    private fun restoreIndex(context: Context, engines: Engines, bytes: ByteArray): Int =
        engines.torrent.importDataSet(bytes.inputStream(), File(context.cacheDir, "restauration-index.db"))

    /** What a backup holds, for the screen before restoring. */
    fun summary(parts: Map<String, ByteArray>): String {
        val n = parts.keys.count { it.startsWith("fichiers/") || it.startsWith("prives/") || it.startsWith("scelles/") }
        val t = parts.keys.count { it.startsWith("transferts/") }
        return "Réglages, eMule, torrents, amis, conversations et clés : $n fichier(s)" + if (t > 0) ", et $t fichier(s) de transferts en cours" else ""
    }

    /**
     * Puts a backup back. The networks are stopped first; the app must restart afterwards (the
     * caller does it), since every store reads its file at start.
     */
    fun restore(context: Context, engines: Engines, prefs: Prefs, parts: Map<String, ByteArray>): Int {
        // RS-71: the index first, while its engine still runs (the networks stop just after)
        val indexed = parts[INDEX_PART]?.let { bytes ->
            runCatching { restoreIndex(context, engines, bytes) }.onFailure { Journal.w(TAG, "Index des torrents non restauré", it) }.getOrNull()
        }
        indexed?.let { Journal.i(TAG, "Index des torrents restauré : $it torrent(s)") }
        runCatching { engines.stop() }
        // Nothing of this run may write over the restored files before the restart: the history,
        // the traffic and the settings are frozen, and the settings are written at once (commit).
        runCatching { engines.automation.freeze() }
        prefs.commitWrites = true
        val root = context.filesDir.canonicalFile
        var n = 0
        fun target(rel: String): File {
            val f = File(root, rel).canonicalFile
            require(f.path.startsWith(root.path + File.separator)) { "chemin refusé : $rel" }
            return f
        }
        for ((name, bytes) in parts) {
            runCatching {
                when {
                    name.startsWith("fichiers/") -> {
                        val rel = name.removePrefix("fichiers/")
                        // an older backup may hold a file sealed by another phone's key: written only if this phone opens it
                        val alias = SEALED[rel]
                        if (alias != null && runCatching { KeystoreSealer(alias).open(bytes) }.isFailure) {
                            Journal.i(TAG, "Fichier scellé par un autre téléphone ignoré : $rel")
                            return@runCatching
                        }
                        target(rel).let { f -> f.parentFile?.mkdirs(); atomic(f, bytes) }
                    }

                    name == FLUX_PART || name == FLUX_PART.removeSuffix(".gz") + FeedStore.KNOWN_SUFFIX + ".gz" -> restoreFlux(root, name, bytes)

                    name.startsWith("prives/") -> PrivateStore.writeBytes(target(name.removePrefix("prives/")), bytes)

                    name.startsWith("scelles/") -> {
                        val rel = name.removePrefix("scelles/")
                        val alias = SEALED[rel] ?: return@runCatching
                        target(rel).let { f -> f.parentFile?.mkdirs(); atomic(f, KeystoreSealer(alias).seal(bytes)) }
                    }

                    name == "emule-identite.txt" -> engines.ed2k.importIdentity(String(bytes))

                    name == "secrets/virustotal.txt" -> engines.fileKeys.virusTotal = String(bytes)

                    name == "secrets/seedbox.json" -> {
                        val store = fr.lillite.partage.SeedboxStore.shared(context)
                        val arr = org.json.JSONArray(String(bytes))
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val kind = runCatching { fr.lillite.partage.search.seedbox.SeedboxKind.valueOf(o.getString("kind")) }.getOrNull() ?: continue
                            store.save(fr.lillite.partage.search.seedbox.SeedboxConfig(
                                o.getString("id"), o.getString("name"), kind, o.getString("url"), o.optString("username"), o.optString("secret"),
                                fr.lillite.partage.search.seedbox.SendOptions(o.optString("folder"), o.optString("label"), o.optBoolean("paused"), o.optBoolean("sequential")),
                                certPin = o.optString("pin"),
                                notifyFinished = o.optBoolean("notify"),
                            ))
                        }
                    }

                    name == "reglages.json" -> restoreSettings(context, prefs, Json.parseToJsonElement(String(bytes)) as JsonObject)

                    name.startsWith("transferts/") -> HandoverArrival.placeTransfer(context, engines, name, bytes)

                    else -> return@runCatching
                }
                n++
            }.onFailure { Journal.w(TAG, "Élément non restauré : $name (${it.message})") }
        }
        Journal.i(TAG, "Sauvegarde restaurée : $n élément(s)")
        return n + if (indexed != null) 1 else 0
    }

    /**
     * The settings of the backup, except the folders: a folder chosen on another phone (an
     * address « content:// ») means nothing here, so this phone's own choice is kept.
     */
    private fun restoreSettings(context: Context, prefs: Prefs, saved: JsonObject) {
        val granted = runCatching { context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet() }.getOrDefault(emptySet())
        fun fix(saved: JsonElement, mine: JsonElement?): JsonElement = when {
            saved is JsonObject -> JsonObject(saved.mapValues { (k, v) -> fix(v, (mine as? JsonObject)?.get(k)) })

            saved is JsonPrimitive && saved.isString && saved.content.startsWith("content://") && saved.content !in granted -> mine ?: JsonPrimitive("")

            saved is JsonArray && saved.any { it is JsonPrimitive && it.isString && it.content.startsWith("content://") } ->
                JsonArray(saved.filter { !(it is JsonPrimitive && it.isString && it.content.startsWith("content://")) || (it as JsonPrimitive).content in granted })

            else -> saved
        }
        // OA-92: a backup made before a reorganisation (bar, opening page) goes through the same
        // one-time moves as settings stored on the phone, at once rather than at the next launch
        prefs.update { cur -> runCatching { fr.lillite.partage.migrate(prefs.fromJson(fix(saved, prefs.toJson(cur)))) }.getOrDefault(cur) }
    }

    private fun atomic(f: File, bytes: ByteArray) {
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /**
     * Starts the app again after a restore (CF-63, CF-65): every engine and store reads its
     * files once, at launch. The launcher activity is asked for first, then this process ends.
     */
    fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        context.startActivity(Intent.makeRestartActivityTask(launch.component))
        // Lets the last asynchronous writes of other stores (SharedPreferences apply) reach the disk.
        // Runs off the main thread: every caller goes through withContext(Dispatchers.IO).
        Thread.sleep(1_500)
        Runtime.getRuntime().exit(0)
    }

    // ---- CF-63: one file, by hand ----

    fun exportTo(context: Context, engines: Engines, prefs: Prefs, uri: Uri, password: CharArray) {
        val bytes = BackupArchive.write(collect(context, engines, prefs), password)
        context.contentResolver.openToReplace(uri)!!.use { it.write(bytes) }
        Journal.i(TAG, "Sauvegarde complète écrite (${bytes.size / 1024} Kio)")
    }

    fun readFrom(context: Context, uri: Uri, password: CharArray): Map<String, ByteArray> {
        val bytes = context.contentResolver.openInputStream(uri)!!.use { s ->
            val bo = java.io.ByteArrayOutputStream(); val buf = ByteArray(65536); var total = 0L
            while (true) { val r = s.read(buf); if (r < 0) break; total += r; require(total <= BackupArchive.MAX_BYTES) { "Fichier trop grand" }; bo.write(buf, 0, r) }
            bo.toByteArray()
        }
        return BackupArchive.read(bytes, password)
    }

    // ---- CF-64: scheduled, into a chosen folder, keeping the newest ----

    private val passwordFile get() = "sauvegarde-mdp.bin"

    /** The password of the scheduled backups, sealed by the Keystore (never in the settings). */
    fun schedulePassword(context: Context): CharArray? = runCatching {
        val f = File(context.filesDir, passwordFile)
        if (f.isFile) String(KeystoreSealer("partage-sauvegarde").open(f.readBytes())).toCharArray() else null
    }.getOrNull()

    fun setSchedulePassword(context: Context, password: CharArray?) {
        val f = File(context.filesDir, passwordFile)
        if (password == null || password.isEmpty()) { f.delete(); return }
        atomic(f, KeystoreSealer("partage-sauvegarde").seal(String(password).toByteArray()))
    }

    private val _lastError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** The last failure of a scheduled backup, for the screen (null: the last one went through). */
    val lastError: kotlinx.coroutines.flow.StateFlow<String?> = _lastError

    /** A password is kept for the scheduled backups (checked without opening it). */
    fun hasSchedulePassword(context: Context) = File(context.filesDir, passwordFile).isFile

    fun runIfDue(context: Context, engines: Engines, prefs: Prefs, force: Boolean = false): Boolean {
        val s = prefs.settings.value
        if (!force && !BackupRotation.due(s.lastBackupAt, s.backupEveryDays, System.currentTimeMillis())) return false
        if (s.backupFolder.isBlank()) { _lastError.value = "Aucun dossier choisi"; return false }
        val password = schedulePassword(context) ?: run { _lastError.value = "Mot de passe de sauvegarde absent : le saisir de nouveau"; return false }
        return runCatching {
            val tree = s.backupFolder.toUri()
            val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val name = BackupRotation.name(java.time.LocalDateTime.now())
            // The whole file is ready before anything appears in the folder: a failure never leaves
            // an empty or partial backup that would count among the newest and push out good ones.
            val bytes = BackupArchive.write(collect(context, engines, prefs), password)
            val doc = DocumentsContract.createDocument(context.contentResolver, dir, "application/octet-stream", name) ?: error("Le dossier refuse le fichier")
            runCatching { context.contentResolver.openOutputStream(doc, "w")!!.use { it.write(bytes) } }
                .onFailure { e -> runCatching { DocumentsContract.deleteDocument(context.contentResolver, doc) }; throw e }
            // Only our own files of this form are ever deleted from the folder.
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val names = HashMap<String, String>()
            context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
                // Only whole files count (an older failure could have left a stub): a stub never pushes a good backup out.
                while (c.moveToNext()) if (c.isNull(2) || c.getLong(2) > BackupArchive.HEADER_BYTES) names[c.getString(1)] = c.getString(0)
            }
            BackupRotation.toDelete(names.keys.toList(), s.backupKeep).forEach { n ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, DocumentsContract.buildDocumentUriUsingTree(tree, names[n])) }
            }
            prefs.update { it.copy(lastBackupAt = System.currentTimeMillis()) }
            _lastError.value = null
            Journal.i(TAG, "Sauvegarde planifiée écrite : $name")
            true
        }.getOrElse { _lastError.value = it.message ?: it.javaClass.simpleName; Journal.w(TAG, "Sauvegarde planifiée impossible", it); false }
    }
}
