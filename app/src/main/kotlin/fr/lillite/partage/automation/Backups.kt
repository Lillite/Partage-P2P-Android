package fr.lillite.partage.automation

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import fr.lillite.partage.Engines
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.Prefs
import fr.lillite.partage.R
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupArchive
import fr.lillite.partage.core.backup.BackupContent
import fr.lillite.partage.core.backup.BackupFile
import fr.lillite.partage.core.backup.BackupListing
import fr.lillite.partage.core.backup.BackupRotation
import fr.lillite.partage.core.backup.ReadBack
import fr.lillite.partage.core.backup.ScheduledBackup
import fr.lillite.partage.core.backup.StagedRestore
import fr.lillite.partage.core.feed.FeedStore
import fr.lillite.partage.core.files.writeBytesAtomically
import fr.lillite.partage.core.security.PrivateStore
import fr.lillite.partage.files.openToReplace
import fr.lillite.partage.i18n.appText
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
    internal val SEALED = mapOf(
        "cardigann/cles.bin" to "partage-cles-sites",
        "acces-sites.bin" to "partage-acces-sites",
        "medias/cles-medias.bin" to "partage-cles-medias",
        "rss-cles.bin" to "partage-flux-prives",
        "webui-totp.bin" to "partage-webui-totp",
        // LE-47, LE-49: the bot token and the mail application password
        "notify-secrets.bin" to "partage-notify-secrets",
        // only the passwords' hashes and the API keys: a restored phone keeps its web interface
        "webui-secrets.bin" to "partage-webui-secrets",
        "webui-cert-importe.bin" to "partage-webui-cert",
        "commande-code.bin" to "partage-commande",
        fr.lillite.partage.mutable.MutableKey.FILE to fr.lillite.partage.mutable.MutableKey.ALIAS,
        // LF-20: the chat's identities, nicknames, rooms and blocked authors
        "chat-biglybt.bin" to "partage-chat-biglybt", "irc-annonces.bin" to "partage-irc-annonces",
        // LH-9: the Tribler identity, so that a restored phone is the same peer for Tribler
        "tribler-cle.bin" to "partage-tribler",
    )

    /** Not saved: downloads, logs, crash reports, the I2P router, caches, the eMule key (its own part), the seedboxes (their own part). */
    private val SKIP_DIRS = setOf("telechargements", "journal", "plantages", "i2pd", "passage", "cache", StagedRestore.FOLDER)
    private val SKIP_FILES = setOf("ed2k/cryptkey.dat", "ed2k/cryptkey.sealed", "seedbox.json", "webui-totp.bin.tmp", "sauvegarde-mdp.bin", BackupNotices.FILE)

    /** In these folders, only the top-level files (definitions and databases are downloaded again). */
    private val TOP_ONLY = setOf("cardigann", "medias")

    /** Lists the app downloads again by itself: too big to be saved, nobody misses them. */
    private val AGAIN = Regex("""(bittorrent/(listes-blocage|ipfilter).*|ed2k/(geoip|ipfilter).*|(cardigann|medias)/.*|images-.*)""")
    private const val MAX_DEPTH = 10
    private const val MAX_FILE = 16L * 1024 * 1024

    /**
     * RS-105: the eMule catalogue, a SQLite base open while the app runs: never copied byte for byte
     * (RS-71); it is made again by importing its collections and lists.
     */
    internal val CATALOG_FILES = Regex("""ed2k/catalogue-emule\.db(-wal|-shm|-journal)?""")

    /**
     * RS-137: the local eMule index's SQLite base, never copied live either; its text journal
     * (`ed2k/index-emule.tsv`, the answers of the user's searches) is saved as before and taken in
     * again by the base after a restore.
     */
    internal val EMULE_INDEX_FILES = Regex("""ed2k/index-emule\.db(-wal|-shm|-journal)?""")

    /**
     * RS-71: the SQLite index is never copied from its live files (a copy taken while it writes
     * is not consistent, and it often passes [MAX_FILE]); a consistent copy made by the index
     * itself goes in [INDEX_PART], compressed, when it fits in [MAX_INDEX_MIB].
     */
    internal val INDEX_FILES = Regex("""bittorrent/dht-index\.db(-wal|-shm|-journal)?""")
    const val INDEX_PART = "index/index-torrents.db.gz"

    /**
     * IP-1: the live files of the I2P catalogue (an SQLite index too) are never copied either: a
     * copy taken while it writes is not consistent, and it passes [MAX_FILE] soon. The catalogue
     * fills itself again from the I2P DHT and trackers after a restore.
     */
    internal val I2P_CATALOGUE_FILES = Regex("""bittorrent/i2p-catalogue/i2p-index\.db(-wal|-shm|-journal)?""")

    /**
     * PF-E7: the same for the base of the Flux, never copied from its live files; while the Flux is
     * kept there, its log of an earlier version (kept a few days after its conversion) is not saved
     * either: a consistent copy written as such a log goes in [FLUX_PART], compressed, when it fits
     * in [MAX_FLUX_MIB]. Put back, it is merged into the base at the next start (nothing lost).
     */
    internal val FLUX_FILES = Regex("""flux\.(db(-wal|-shm|-journal|\.tmp.*|\.echec)?|repli\.jsonl.*)""")
    const val FLUX_PART = "flux/flux.jsonl.gz"
    internal val FLUX_PARTS = setOf(FLUX_PART, FLUX_PART.removeSuffix(".gz") + FeedStore.KNOWN_SUFFIX + ".gz")

    /** The parts that can be big: files, never whole in memory (PN-15). */
    internal val BIG_PARTS = FLUX_PARTS + INDEX_PART
    const val MAX_FLUX_MIB = 32
    private const val FLUX_LOG = "flux.jsonl"
    private val FLUX_LOGS = setOf(FLUX_LOG, FLUX_LOG + FeedStore.KNOWN_SUFFIX)
    private val FLUX_FALLBACKS = setOf("flux.repli.jsonl", "flux.repli.jsonl" + FeedStore.KNOWN_SUFFIX)
    const val MAX_INDEX_MIB = 64
    private const val SKIP_RATIO = 8

    /** Files of a backup being made or opened, never kept. */
    private fun scratch(context: Context) = File(context.cacheDir, "sauvegarde").apply { mkdirs() }

    private val runStarted = System.currentTimeMillis()

    /** Deletes what an earlier run of the app left of a backup it was cut in. */
    fun cleanScratch(context: Context) = scratch(context).listFiles { f -> f.lastModified() < runStarted }.orEmpty().forEach { it.delete() }

    /** Everything a backup holds. Its big parts are files of [scratch], deleted when it is closed. */
    @Synchronized
    fun collect(context: Context, engines: Engines?, prefs: Prefs, scratch: File = scratch(context)): BackupContent {
        val out = LinkedHashMap<String, ByteArray>()
        val big = LinkedHashMap<String, File>()
        out["reglages.json"] = prefs.toJson(prefs.settings.value).toString().toByteArray()
        val missing = ArrayList<String>()
        appFiles(context.filesDir, out, missing)
        scratch.mkdirs()
        // PN-21: from the rescue page the engines may not open: what they alone can give is left out
        if (engines != null) {
            engineParts(context, engines, out, big, scratch, missing)
        } else {
            Journal.w(TAG, "Sauvegarde sans les moteurs : ni Flux, ni index, ni identité eMule")
            missing += listOf(R.string.prot_part_identite, R.string.prot_part_flux, R.string.prot_part_index).map { appText(it) }
        }
        runCatching { seedboxes(context)?.let { out["secrets/seedbox.json"] = it } }.onFailure { missing += "seedbox" }
        return BackupContent(out, big, missing)
    }

    /** One part that fails never takes the others away: it is added to [missing], in words for the user. */
    private fun engineParts(
        context: Context, engines: Engines, out: MutableMap<String, ByteArray>, big: MutableMap<String, File>, scratch: File, missing: MutableList<String>,
    ) {
        fun part(name: Int, block: () -> Boolean) {
            val whole = runCatching(block).onFailure { Journal.w(TAG, "${appText(name)} : non sauvegardé", it) }.getOrDefault(false)
            if (!whole) missing += appText(name)
        }
        part(R.string.prot_part_flux) { fluxParts(context, engines, out, big, scratch) }
        part(R.string.prot_part_index) {
            indexPart(context, engines, scratch)?.let { big[INDEX_PART] = it }
            // kept in memory: its own file is saved with the others
            INDEX_PART in big || !engines.torrent.dhtIndex.engine.startsWith("SQLite")
        }
        part(R.string.prot_part_identite) {
            out["emule-identite.txt"] = engines.ed2k.exportIdentity().toByteArray()
            true
        }
        runCatching { engines.fileKeys.virusTotal?.let { out["secrets/virustotal.txt"] = it.toByteArray() } }
    }

    /** The files of the app, opened when they are sealed: another phone has other keys. */
    private fun appFiles(root: File, out: MutableMap<String, ByteArray>, missing: MutableList<String>) {
        root.walkTopDown().maxDepth(MAX_DEPTH)
            .onEnter { d -> d == root || entered(d.relativeTo(root).invariantSeparatorsPath) }
            .filter { it.isFile }
            .forEach { f ->
                val path = f.relativeTo(root).invariantSeparatorsPath
                if (!saved(path, f)) return@forEach
                if (f.length() > MAX_FILE) {
                    if (!AGAIN.matches(path)) missing += path
                    return@forEach
                }
                runCatching {
                    val alias = SEALED[path]
                    when {
                        alias != null -> out["scelles/$path"] = KeystoreSealer(alias).open(f.readBytes())
                        PrivateStore.isSealed(f) -> out["prives/$path"] = checkNotNull(PrivateStore.readBytes(f)) { "illisible" }
                        else -> out["fichiers/$path"] = f.readBytes()
                    }
                }.onFailure {
                    Journal.w(TAG, "Fichier non sauvegardé : $path (${it.javaClass.simpleName})")
                    if (f.exists()) missing += path // a list may delete its file meanwhile: nothing is lost
                }
            }
    }

    private fun entered(dir: String) = if ('/' in dir) dir.substringBefore('/') !in TOP_ONLY else dir !in SKIP_DIRS

    /** What the app put aside because it was damaged, and its marks: they say nothing on another phone. */
    internal val DAMAGED = Regex("""\.(illisible|abimee|a-reparer|a-vider)""")

    private fun saved(path: String, f: File): Boolean {
        val ownCopy = INDEX_FILES.matches(path) || FLUX_FILES.matches(path) || CATALOG_FILES.matches(path) ||
            EMULE_INDEX_FILES.matches(path) || I2P_CATALOGUE_FILES.matches(path)
        val passing = f.name.endsWith(".tmp") || DAMAGED.containsMatchIn(f.name) || f.name.endsWith(".passage")
        return path !in SKIP_FILES && !ownCopy && !passing
    }

    private fun seedboxes(context: Context): ByteArray? {
        val arr = org.json.JSONArray()
        fr.lillite.partage.SeedboxStore.shared(context).list.value.forEach { b ->
            arr.put(org.json.JSONObject().put("id", b.id).put("name", b.name).put("kind", b.kind.name).put("url", b.url)
                .put("username", b.username).put("secret", b.secret).put("folder", b.defaults.folder).put("label", b.defaults.label)
                .put("paused", b.defaults.paused).put("sequential", b.defaults.sequential)
                .put("pin", b.certPin).put("notify", b.notifyFinished))
        }
        return if (arr.length() > 0) arr.toString().toByteArray() else null
    }

    /** PF-E7: the Flux kept in its base, saved as a log of an earlier version (see [FLUX_FILES]). False when it is not saved whole. */
    private fun fluxParts(context: Context, engines: Engines, out: MutableMap<String, ByteArray>, big: MutableMap<String, File>, scratch: File): Boolean {
        val store = engines.flux.store
        val root = context.filesDir
        if (!store.onDisk) {
            if (!File(root, "flux.db").exists()) return true
            // the base did not open this time: what came meanwhile is in its fallback log, saved as it
            // is (merged into the base at the next start), never the log of an earlier version
            FLUX_LOGS.forEach { out.remove("fichiers/$it") }
            FLUX_FALLBACKS.map { File(root, it) }.filter { it.isFile && it.length() <= MAX_FILE }
                .forEach { f -> runCatching { out["fichiers/${f.name}"] = f.readBytes() } }
            return false
        }
        FLUX_LOGS.forEach { out.remove("fichiers/$it") }
        val tmp = File(scratch, "sauvegarde-$FLUX_LOG")
        val known = File(tmp.path + FeedStore.KNOWN_SUFFIX)
        val limit = MAX_FLUX_MIB * 1024L * 1024
        val parts = ArrayList<File>()
        try {
            // the copy written whole first (about the size of the base, never more): no room, no copy
            if (roomIn(context, scratch) < store.diskBytes + limit) {
                Journal.i(TAG, "Flux non sauvegardé : pas assez de place pour sa copie (${store.diskBytes / 1_048_576} Mio)")
                return false
            }
            if (store.exportLog(tmp, Long.MAX_VALUE)) listOf(tmp, known).mapNotNullTo(parts) { gzipAtMost(it, limit, scratch) }
            if (parts.size == FLUX_PARTS.size) {
                big += FLUX_PARTS.zip(parts)
            } else {
                Journal.i(TAG, "Flux trop gros pour la sauvegarde (${store.size} éléments, plus de $MAX_FLUX_MIB Mio compressé) : gardé sur le téléphone")
            }
        } finally {
            tmp.delete()
            known.delete()
            if (FLUX_PART !in big) parts.forEach { it.delete() }
        }
        return FLUX_PART in big
    }

    /** The room a copy may take in [dir], the caches Android may clear for it counted. */
    private fun roomIn(context: Context, dir: File): Long = runCatching {
        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(dir))
    }.getOrDefault(dir.usableSpace)

    /**
     * RS-71: the index as a consistent SQLite copy, compressed; null when the index is kept in
     * memory (its file is then saved as any other) or the copy passes [MAX_INDEX_MIB] compressed.
     */
    private fun indexPart(context: Context, engines: Engines, scratch: File): File? {
        val index = engines.torrent.dhtIndex
        if (!index.engine.startsWith("SQLite")) return null
        // far too big to fit compressed (an index compresses about 3 times, its search tables left out):
        // no full copy written to the cache only to find it out
        if (index.diskBytes > MAX_INDEX_MIB * 1024L * 1024 * SKIP_RATIO) {
            Journal.i(TAG, "Index des torrents trop gros pour la sauvegarde (${index.diskBytes / 1_048_576} Mio) : à exporter depuis sa page")
            return null
        }
        val tmp = File(scratch, "sauvegarde-index.db")
        try {
            // the user's own backup: their own torrents too (the list of them is restored with it)
            index.exportTo(tmp, withOwn = true)
            return gzipAtMost(tmp, MAX_INDEX_MIB * 1024L * 1024, scratch).also {
                if (it == null) Journal.i(TAG, "Index des torrents trop gros pour la sauvegarde (plus de $MAX_INDEX_MIB Mio compressé) : à exporter depuis sa page")
            }
        } finally { tmp.delete() }
    }

    /** [file] compressed (gzip) in [dir], or null as soon as it passes [limit] bytes compressed. */
    private fun gzipAtMost(file: File, limit: Long, dir: File): File? {
        val out = File.createTempFile("sauvegarde", ".gz.tmp", dir)
        var fits = false
        try {
            java.util.zip.GZIPOutputStream(out.outputStream()).use { gz ->
                file.inputStream().use { input ->
                    val chunk = ByteArray(1 shl 16)
                    var n = input.read(chunk)
                    while (n >= 0 && out.length() <= limit) {
                        gz.write(chunk, 0, n)
                        n = input.read(chunk)
                    }
                }
            }
            fits = out.length() <= limit
        } finally {
            if (!fits) out.delete()
        }
        return out.takeIf { fits }
    }

    /** RS-71: puts the saved index back, merged into the index of this phone (nothing it holds is lost). */
    internal fun restoreIndex(context: Context, engines: Engines, saved: java.io.InputStream): Int =
        saved.use { engines.torrent.importDataSet(it, File(scratch(context), "restauration-index.db")) }

    /** What a backup holds, for the screen before restoring. */
    fun summary(content: BackupContent): String {
        val n = content.names.count { it.startsWith("fichiers/") || it.startsWith("prives/") || it.startsWith("scelles/") }
        val made = if (content.at > 0) date(content.at) + ". " else ""
        return made + "Réglages, eMule, torrents, amis, conversations et clés : $n fichier(s). " + holds(BackupListing.of(content.names, content.at, 0))
    }

    /** PN-27: the last backup read back, for the page. */
    fun checked(context: Context, seen: BackupListing): String =
        appText(R.string.sauvegarde_relue, date(seen.at), android.text.format.Formatter.formatFileSize(context, seen.bytes), holds(seen))

    private fun holds(seen: BackupListing) = appText(R.string.sauvegarde_contenu, seen.torrents, seen.downloads, seen.parts)

    private fun date(at: Long): String = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at))

    /**
     * Starts the app again after a restore (CF-63, CF-65): every engine and store reads its
     * files once, at launch. [fr.lillite.partage.RestartActivity], in a process of its own, opens the app once this one has
     * ended: Android drops a screen that dies with its process before it could save its state.
     */
    fun restart(context: Context) {
        context.startActivity(fr.lillite.partage.RestartActivity.intent(context))
        // Lets the last asynchronous writes of other stores (SharedPreferences apply) reach the disk.
        // Runs off the main thread: every caller goes through withContext(Dispatchers.IO).
        Thread.sleep(1_500)
        Runtime.getRuntime().exit(0)
    }

    // ---- CF-63: one file, by hand ----

    /** What a backup lacks, for a sentence: a few names, no paths. */
    fun lacks(missing: List<String>): String =
        missing.take(SHOWN).joinToString { it.substringAfterLast('/') } + if (missing.size > SHOWN) "… (${missing.size})" else ""

    private const val SHOWN = 4

    /** Gives what could not be saved, in words for the user; empty when everything is there. */
    fun exportTo(context: Context, engines: Engines?, prefs: Prefs, uri: Uri, password: CharArray): List<String> {
        // the page made again while the file was being chosen: what was typed is gone
        require(password.size >= MIN_PASSWORD) { appText(R.string.sauvegarde_mdp_perdu) }
        val missing = collect(context, engines, prefs).use { content ->
            // whole and encrypted before the file chosen, maybe a good backup, is emptied
            val ready = File.createTempFile("export", ".tmp", scratch(context))
            try {
                ready.outputStream().buffered(1 shl 16).use { BackupFile.write(content, password, it) }
                context.contentResolver.openToReplace(uri)!!.use { out -> ready.inputStream().use { it.copyTo(out) } }
                // PN-27: said written only once read back where the user put it
                BackupNotices.file(context).checked(ReadBack.of { context.contentResolver.openInputStream(uri)!!.use { BackupFile.inspect(it, password) } })
            } finally {
                ready.delete()
            }
            content.missing
        }
        Journal.i(TAG, if (missing.isEmpty()) "Sauvegarde complète écrite" else "Sauvegarde écrite, sans : ${missing.joinToString()}")
        return missing
    }

    /** The shortest password the pages take. */
    private const val MIN_PASSWORD = 8

    /** Opens a backup. Its big parts are files of the cache, deleted when it is closed. */
    fun readFrom(context: Context, uri: Uri, password: CharArray): BackupContent {
        val dir = scratch(context)
        // read twice, checked whole before anything is used: a copy, still encrypted
        val copy = File.createTempFile("restauration", ".tmp", dir)
        try {
            context.contentResolver.openInputStream(uri)!!.use { copy(it, copy) }
            return BackupFile.read(copy, password, BIG_PARTS::contains) { File.createTempFile("restauration", ".gz.tmp", dir) }
        } finally {
            copy.delete()
        }
    }

    private fun copy(input: java.io.InputStream, to: File) = to.outputStream().use { out ->
        val buf = ByteArray(65536)
        var total = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            total += r
            require(total <= BackupArchive.MAX_BYTES) { "Fichier trop grand" }
            out.write(buf, 0, r)
        }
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
        f.writeBytesAtomically(KeystoreSealer("partage-sauvegarde").seal(String(password).toByteArray()))
    }

    /** A password is kept for the scheduled backups (checked without opening it). */
    fun hasSchedulePassword(context: Context) = File(context.filesDir, passwordFile).isFile

    fun runIfDue(context: Context, engines: Engines, prefs: Prefs, force: Boolean = false): Boolean {
        val s = prefs.settings.value
        if (!force && !BackupRotation.due(s.lastBackupAt, s.backupEveryDays, System.currentTimeMillis())) return false
        // one at a time: a slow online folder can take longer than the time between two tries
        if (force) writing.lock() else if (!writing.tryLock()) return false
        try {
            return write(context, engines, prefs, force)
        } finally {
            writing.unlock()
        }
    }

    private val writing = java.util.concurrent.locks.ReentrantLock()

    private fun write(context: Context, engines: Engines, prefs: Prefs, force: Boolean): Boolean {
        val s = prefs.settings.value
        return runCatching {
            if (s.backupFolder.isBlank()) error(appText(R.string.panne_sauvegarde_dossier))
            val password = schedulePassword(context) ?: error(appText(R.string.panne_sauvegarde_mdp))
            val name = BackupRotation.name(java.time.LocalDateTime.now())
            val missing = collect(context, engines, prefs).use { content ->
                val seen = ScheduledBackup(BackupTree(context, s.backupFolder.toUri()), BackupNotices.file(context))
                    .run(name, s.backupKeep, complete = content.missing.isEmpty(), check = { BackupFile.inspect(it, password) }) { out ->
                        out.buffered(1 shl 16).let { BackupFile.write(content, password, it) }
                    }
                BackupNotices.file(context).checked(seen)
                content.missing
            }
            prefs.update { it.copy(lastBackupAt = System.currentTimeMillis()) }
            BackupNotices.succeeded(context, missing)
            Journal.i(TAG, "Sauvegarde planifiée écrite : $name" + if (missing.isEmpty()) "" else " · sans : ${missing.joinToString()}")
            true
        }.getOrElse {
            Journal.w(TAG, "Sauvegarde planifiée impossible", it)
            BackupNotices.failed(context, it.message ?: it.javaClass.simpleName, asked = force)
            false
        }
    }
}
