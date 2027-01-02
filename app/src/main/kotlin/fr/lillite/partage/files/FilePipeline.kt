package fr.lillite.partage.files

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import fr.lillite.partage.Engines
import fr.lillite.partage.FinishedFiles
import fr.lillite.partage.MainActivity
import fr.lillite.partage.R
import fr.lillite.partage.core.BackgroundErrors
import fr.lillite.partage.core.Classifier
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.Danger
import fr.lillite.partage.core.files.Extractor
import fr.lillite.partage.core.files.Fingerprint
import fr.lillite.partage.core.files.NameCleaner
import fr.lillite.partage.core.files.Organizer
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.VirusTotal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * What happens to a finished download, in order (lot F): clean name (CF-49), tidy folder
 * (CF-50), archives unpacked (CF-34), programs checked (CF-52), then the copy to the user's
 * folder as before. eMule files stay inside the shared folder, so they are still shared; torrents
 * are moved by libtorrent itself, so they keep seeding.
 */
class FilePipeline(private val context: Context, private val engines: Engines, val trash: Trash, val virusTotal: VirusTotal) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + BackgroundErrors.handler("Fichiers"))
    private val settings get() = engines.prefs.settings.value.files
    private val done = context.getSharedPreferences("fichiers-traites", Context.MODE_PRIVATE)
    /** One extraction at a time: they are heavy on the storage. */
    private val extracting = Mutex()

    /** The separate RAR extension (UnRAR), when installed: RAR archives go through it. */
    val rar = RarExtension(context)

    /** An extraction in progress, for the screens. */
    data class Work(val name: String, val bytes: Long)

    private val _work = MutableStateFlow<Work?>(null)
    val work: StateFlow<Work?> = _work.asStateFlow()

    /** Last VirusTotal verdict by file path (this run only). */
    private val _verdicts = MutableStateFlow<Map<String, VirusTotal.Verdict>>(emptyMap())
    val verdicts: StateFlow<Map<String, VirusTotal.Verdict>> = _verdicts.asStateFlow()

    // ---- eMule ----

    fun ed2kFinished(id: String, file: File, folder: String?) {
        val step = "$ED2K$id\t${folder.orEmpty()}"
        unfinished.begin(step)
        scope.launch {
            var f = file
            val s = settings
            runCatching {
                if (s.cleanNames) {
                    val clean = NameCleaner.clean(f.name, s.nameRules.map { NameCleaner.Rule(it.find, it.replace, it.regex) })
                    if (clean != f.name) {
                        engines.ed2k.rename(id, clean)
                        engines.ed2k.finishedFile(id)?.takeIf { it.isFile }?.let { f = it }
                        Journal.i(TAG, "Nom nettoyé : ${Journal.hidden(f.name)}")
                    }
                }
                // A category with its own folder wins: the user chose where it goes.
                if (s.organize && folder.isNullOrBlank()) {
                    Organizer.folderFor(f.name, tags = tags(f), folders = folders())?.let { dir ->
                        engines.ed2k.setFolder(id, dir)
                        engines.ed2k.finishedFile(id)?.takeIf { it.isFile }?.let { f = it }
                        Journal.i(TAG, "Rangé dans ${Journal.hidden(dir.toString())} : ${Journal.hidden(f.name)}")
                    }
                }
            }.onFailure { Journal.w(TAG, "Traitement de ${Journal.hidden(file.name)}", it) }
            // each step on its own: one that fails unexpectedly never holds back the copy to the user's folder
            BackgroundErrors.guarded(TAG, "contrôle d'un fichier") { check(f) }
            BackgroundErrors.guarded(TAG, "extraction") { if (s.extract) extractQuietly(f) }
            BackgroundErrors.guarded(TAG, "copie du fichier fini") { FinishedFiles.onFinished(context, f, engines.prefs.settings.value.emule.finishedFolder, folder) }
            unfinished.end(step)
            // The rules (CF-86) see the file once it is named, filed and unpacked: where it really is.
            runCatching { engines.automation.downloadDone(f.name, f.absolutePath) }
        }
    }

    // ---- BitTorrent ----

    /**
     * Torrents seen downloading during this run: only those are processed when they finish, so
     * that a torrent completed long ago (libtorrent can announce it again at start) never moves.
     */
    private val seenIncomplete = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Torrents whose copies asked by the rules are all proven: only then may an end action delete their files (DG-71). */
    val copied: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** What was being done to finished files when the app was killed. */
    private val unfinished = UnfinishedWork(File(context.filesDir, "fichiers-a-ranger.txt"))

    /** CF-91: what becomes of the unpacked archives. */
    val heldArchives = HeldArchives(
        File(context.filesDir, "archives-en-attente.txt"), { engines.torrent.filesInUse() ?: engines.torrent.filesSaved() }, { settings.archiveAfter(it) }, { engines.torrent.letGo(it) },
        received = { l -> engines.torrent.receivedHere(l.map { it.absolutePath }) },
    ) { trash.put(it) != null }

    init {
        // What a kill interrupted is taken up again, once the engines have given the download back.
        scope.launch {
            val up = { step: String -> if (step.startsWith(ED2K)) engines.ed2k.downloads.value.isNotEmpty() else engines.torrent.torrents.value.isNotEmpty() }
            unfinished.resume(up) { step ->
                val id = step.removePrefix(ED2K).removePrefix(BT).substringBefore('\t')
                val file = if (step.startsWith(ED2K)) engines.ed2k.finishedFile(id)?.takeIf { it.isFile } else null
                val back = file != null || engines.torrent.torrents.value.any { step == BT + it.id && it.progress >= 1f }
                if (back) {
                    unfinished.end(step)
                    Journal.i(TAG, "Traitement interrompu repris : $id")
                    if (file != null) ed2kFinished(id, file, step.substringAfter('\t', "").ifEmpty { null }) else torrentFinished(id, again = true)
                }
                back
            }
        }
        // The trash empties itself of what is older than the user's delay.
        scope.launch {
            while (true) {
                runCatching { trash.purge() }
                BackgroundErrors.guarded(TAG, "archives en attente") { heldArchives.sweep() }
                delay(3_600_000)
            }
        }
        // An archive kept for its torrent leaves shortly after it.
        scope.launch {
            engines.torrent.torrents.map { list -> list.map { it.id }.toSet() }.distinctUntilChanged().collectLatest {
                delay(HELD_DELAY_MS)
                BackgroundErrors.guarded(TAG, "archives en attente") { heldArchives.sweep() }
            }
        }
        scope.launch {
            engines.torrent.torrents.collect { list -> list.forEach { if (it.progress < 1f) seenIncomplete += it.id } }
        }
    }

    /** [again]: this processing was interrupted by a kill, it is known to be due. */
    @Suppress("CyclomaticComplexMethod") // the lot F steps, each behind its own setting (already so in the baseline)
    fun torrentFinished(id: String, again: Boolean = false): kotlinx.coroutines.Job? {
        if (!again) {
            if (id !in seenIncomplete) return null
            synchronized(done) {
                val set = done.getStringSet("torrents", emptySet()).orEmpty()
                if (id in set) return null
                done.edit { putStringSet("torrents", (set + id).toList().takeLast(5_000).toSet()) }
            }
        }
        unfinished.begin(BT + id)
        // returned so that the end action of the lot 3a waits for this processing
        return scope.launch {
            val s = settings
            val t = engines.torrent.torrents.value.firstOrNull { it.id == id } ?: return@launch
            val d = engines.torrent.detail(id) ?: return@launch
            var base = File(t.savePath)
            runCatching {
                // Only torrents in the default folder move: a folder the user picked stays.
                if (s.organize && base.canonicalPath == engines.btDownloadDir.canonicalPath) {
                    val files = d.files.map { Classifier.File(it.path, it.size) }
                    val first = d.files.firstOrNull()?.let { File(base, it.path) }
                    Organizer.folderFor(t.name, files, first?.let(::tags), folders())?.let { dir ->
                        val target = File(engines.btDownloadDir, dir).apply { mkdirs() }
                        // files of the same names there: the torrent stays, and is handled where it is
                        if (!engines.torrent.move(id, target.absolutePath)) return@let
                        // libtorrent moves in the background: wait for it before unpacking.
                        var waited = 0
                        while (waited < 600 && engines.torrent.torrents.value.firstOrNull { it.id == id }?.savePath?.let { File(it).canonicalPath } != target.canonicalPath) {
                            delay(1_000); waited++
                        }
                        base = target
                        Journal.i(TAG, "Torrent rangé dans ${Journal.hidden(dir.toString())} : ${Journal.hidden(t.name)}")
                    }
                }
                if (s.cleanNames && d.files.size == 1) {
                    val f = d.files[0]
                    val clean = NameCleaner.clean(f.path.substringAfterLast('/'), s.nameRules.map { NameCleaner.Rule(it.find, it.replace, it.regex) })
                    if (clean != f.path.substringAfterLast('/')) {
                        val done = engines.torrent.renameFile(id, f.index, f.path.substringBeforeLast('/', "").let { if (it.isEmpty()) clean else "$it/$clean" })
                        Journal.i(TAG, if (done) "Nom nettoyé : $clean" else "Nom gardé : un autre fichier s'appelle déjà ainsi")
                    }
                }
            }.onFailure { Journal.w(TAG, "Traitement du torrent ${Journal.hidden(t.name)}", it) }
            delay(3_000)
            val now = engines.torrent.detail(id)?.files ?: d.files
            // LD-25: BitTorrent's own extraction choice and its categories, else the general one
            val private = engines.torrent.isPrivateTorrent(id)
            val unpack = engines.btSettings().automation.extractChoice(s.extract, t.category)
            now.map { File(base, it.path) }.filter { it.isFile }.forEach { f ->
                BackgroundErrors.guarded(TAG, "contrôle d'un fichier") { check(f) }
                BackgroundErrors.guarded(TAG, "extraction") { if (unpack) extractQuietly(f, private) }
            }
            runCatching { OrganizeFinished.run(context, engines.btSettings().organize, t.name, now.map { File(base, it.path) }.filter { it.isFile }) }
                .onFailure { Journal.w(TAG, "Organisation du torrent ${Journal.hidden(t.name)}", it) }
                .getOrNull()?.forEach { (title, text) -> notify(title, text, t.name) }
            // The rules (CF-86): the file of a one-file torrent, the torrent's folder otherwise.
            val top = if (now.size == 1) File(base, now[0].path) else File(base, t.name)
            unfinished.end(BT + id)
            if (runCatching { engines.automation.downloadDone(t.name, top.absolutePath) }.getOrDefault(false)) copied += id
        }
    }

    // ---- Archives (CF-34) ----

    private suspend fun extractQuietly(f: File, private: Boolean? = null) {
        if (Extractor.kindOf(f) == null && !Regex("(?i)\\.7z\\.001$").containsMatchIn(f.name)) return
        when (val r = extract(f, null, private)) {
            is Extractor.Result.Done -> notify(appText(R.string.nt_archive_extraite), appText(R.string.nt_archive_extraite_texte, f.name, r.files.toString(), r.dir.name), f.name)
            Extractor.Result.NeedsPassword -> notify(appText(R.string.nt_mot_passe_demande), appText(R.string.nt_mot_passe_demande_texte, f.name), f.name)
            is Extractor.Result.Failed -> notify(appText(R.string.nt_extraction_impossible), appText(R.string.em_libelle_valeur, f.name, r.reason), f.name)
            is Extractor.Result.Unsupported ->
                if (r.rarExtensionMissing) notify(appText(R.string.nt_archive_rar), appText(R.string.nt_archive_rar_texte, f.name), f.name)
            Extractor.Result.LaterVolume -> Unit
        }
    }

    /** What Android can really give in [dir], clearable caches included. */
    @android.annotation.SuppressLint("UsableSpace") // only the fallback when StorageManager fails
    fun freeBytes(dir: File): Long = runCatching {
        val sm = context.getSystemService(android.os.storage.StorageManager::class.java)
        sm.getAllocatableBytes(sm.getUuidForPath(dir))
    }.getOrElse { runCatching { dir.usableSpace }.getOrDefault(0L) }

    /** Unpacks [f] next to itself (also from « Mes fichiers », with a password). [private]: its torrent, when known. */
    suspend fun extract(f: File, password: CharArray?, private: Boolean? = null): Extractor.Result = extracting.withLock {
        _work.value = Work(f.name, 0)
        val free = f.parentFile?.let { freeBytes(it) } ?: 0L
        // asked now: its torrent may leave the list meanwhile
        val brought = runCatching { engines.torrent.receivedHere(Extractor.volumes(f).map { it.absolutePath }) }.getOrNull()
        val r = runCatching {
            Extractor.extract(f, password = password, limits = Extractor.Limits(maxBytes = (free - 200L * 1024 * 1024).coerceAtLeast(0)),
                progress = { b -> if (b - (_work.value?.bytes ?: 0) > 4L * 1024 * 1024) _work.value = Work(f.name, b) },
                rar = rar.takeIf { it.ready() })
        }.getOrElse { Extractor.Result.Failed(it.message ?: "erreur") }
        // The password was only for this attempt: wiped, never kept nor logged.
        password?.fill('\u0000')
        _work.value = null
        when (r) {
            is Extractor.Result.Done -> {
                Journal.i(TAG, "Extrait : ${Journal.hidden(f.name)} → ${Journal.hidden(r.dir.name)} (${r.files} fichiers)")
                synchronized(done) {
                    val set = done.getStringSet("extraits", emptySet()).orEmpty()
                    done.edit { putStringSet("extraits", (set + r.dir.absolutePath).toList().takeLast(5_000).toSet()) }
                }
                extracted.add(r.dir.walkTopDown().filter { it.isFile }.toList())
                runCatching { android.media.MediaScannerConnection.scanFile(context, r.dir.walkTopDown().filter { it.isFile }.map { it.path }.take(2_000).toList().toTypedArray(), null, null) }
                heldArchives.unpacked(Extractor.volumes(f), private, brought)
                r.dir.walkTopDown().filter { it.isFile }.take(500).forEach { check(it) }
            }
            is Extractor.Result.Failed -> Journal.w(TAG, "Extraction de ${Journal.hidden(f.name)} : ${r.reason}")
            else -> Unit
        }
        return r
    }

    /** Folders made by an extraction: never taken for leftovers of a removed torrent. */
    val extractedFolders: Set<String> get() = done.getStringSet("extraits", emptySet()).orEmpty()

    /** The traces are erased: what is gone is not noted any more. */
    fun forgetGone() {
        extracted.forgetGone()
        synchronized(done) { done.edit { putStringSet("extraits", extractedFolders.filterTo(HashSet()) { File(it).isDirectory }) } }
    }

    /** What the app unpacked, for « Mes fichiers ». */
    internal val extracted = ExtractedFiles(File(context.filesDir, "fichiers-extraits.txt"))

    // ---- Safety (CF-52) ----

    /** Warns about a dangerous name, and asks VirusTotal about programs and archives when allowed. */
    private fun check(f: File) {
        val s = settings
        val v = Danger.check(f.name)
        if (s.warnDangerous && v.level == Danger.Level.DANGER) notify(appText(R.string.nt_fichier_suspect), appText(R.string.em_libelle_valeur, f.name, v.reason), f.name)
        val worth = v.level != Danger.Level.NONE || Extractor.kindOf(f) != null
        if (s.virusTotal && s.virusTotalAuto && worth) scope.launch { scan(f) }
    }

    /** The VirusTotal verdict for [f] (only its SHA-256 is sent). */
    suspend fun scan(f: File): VirusTotal.Verdict {
        val sha = runCatching { Fingerprint.of(f).sha256 }.getOrElse { return VirusTotal.Verdict.Failed("lecture impossible") }
        val r = virusTotal.check(sha)
        _verdicts.value = _verdicts.value + (f.path to r)
        if (r is VirusTotal.Verdict.Known && (r.dangerous || r.doubtful)) {
            Journal.w(TAG, "VirusTotal : ${Journal.hidden(f.name)} signalé par ${r.malicious}/${r.total} antivirus")
            val title = appText(if (r.dangerous) R.string.nt_fichier_dangereux else R.string.nt_fichier_douteux)
            notify(title, appText(R.string.nt_antivirus_texte, f.name, r.malicious.toString(), r.total.toString()), f.name)
        }
        return r
    }

    // ---- helpers ----

    private fun folders() = settings.let { Organizer.Folders(movies = it.moviesFolder, series = it.seriesFolder, music = it.musicFolder) }

    /** Artist, album and year of an audio file, read by Android. */
    private fun tags(f: File): Organizer.Tags? {
        if (f.extension.lowercase() !in setOf("mp3", "flac", "m4a", "ogg", "opus", "wav", "aac", "wma", "alac", "ape")) return null
        val r = MediaMetadataRetriever()
        return runCatching {
            r.setDataSource(f.path)
            Organizer.Tags(
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.take(4)?.toIntOrNull(),
            )
        }.getOrNull().also { runCatching { r.release() } }
    }

    private fun notify(title: String, text: String, key: String) = runCatching {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, appText(R.string.nt_fichiers_canal), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, 7600, Intent(context, MainActivity::class.java).putExtra(EXTRA_LIBRARY, true)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val discreet = engines.prefs.settings.value.privateLockScreen
        val b = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true)
            .setVisibility(if (discreet) NotificationCompat.VISIBILITY_PRIVATE else NotificationCompat.VISIBILITY_PUBLIC)
            .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(title).build())
        fr.lillite.partage.QuietHours.apply(context, engines.prefs.settings.value, b, "fichier")
        nm.notify(7600 + (key.hashCode() and 0x3FF), b.build())
    }

    companion object {
        private const val TAG = "Fichiers"

        /** Time for a removed torrent to have let its files go. */
        private const val HELD_DELAY_MS = 10_000L
        private const val ED2K = "ed:"
        private const val BT = "bt:"
        private const val CHANNEL = "fichiers"
        const val EXTRA_LIBRARY = "mes-fichiers"
    }
}
