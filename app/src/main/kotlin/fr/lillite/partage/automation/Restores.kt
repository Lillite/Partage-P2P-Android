package fr.lillite.partage.automation

import android.content.Context
import fr.lillite.partage.Engines
import fr.lillite.partage.KeystoreSealer
import fr.lillite.partage.Prefs
import fr.lillite.partage.R
import fr.lillite.partage.SeedboxStore
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.backup.BackupContent
import fr.lillite.partage.core.backup.StagedRestore
import fr.lillite.partage.core.security.PrivateStore
import fr.lillite.partage.i18n.appText
import fr.lillite.partage.search.seedbox.SeedboxConfig
import fr.lillite.partage.search.seedbox.SeedboxKind
import fr.lillite.partage.search.seedbox.SendOptions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Puts a backup back (CF-63), whole or not at all (PN-3): [prepare] writes everything beside the
 * files in use, the app starts again, and that start puts it in place before anything reads a file
 * ([putFilesBack], [putRestBack]). An app ended in between does it at the start after.
 */
object Restores {
    private const val TAG = "Sauvegarde"
    private const val SETTINGS = "reglages.json"
    private const val IDENTITY = "emule-identite.txt"
    private const val VIRUSTOTAL = "secrets/virustotal.txt"
    private const val SEEDBOX = "secrets/seedbox.json"

    /** Parts that a store takes in itself. */
    internal val KEPT = setOf(SETTINGS, IDENTITY, VIRUSTOTAL, SEEDBOX)

    private const val ALIAS = "partage-restauration"

    private fun staged(context: Context): StagedRestore {
        val sealer = KeystoreSealer(ALIAS)
        return StagedRestore(context.filesDir, sealer::seal, sealer::open)
    }

    /**
     * Ready to be put in place by the next start, that the caller asks for. An exception: nothing
     * of the app changed, and it goes on as before. [keepOwn]: the downloads this phone already has
     * keep their own progress, newer than the one of the backup (PN-16).
     */
    fun prepare(context: Context, engines: Engines, prefs: Prefs, content: BackupContent, keepOwn: Boolean = true) {
        val direct = stage(context, engines, content, keepOwn)
        // This run ends here: nothing it writes any more is of use.
        runCatching { engines.automation.freeze() }
        prefs.commitWrites = true
        runCatching { engines.stop() }
        direct.forEach { part ->
            runCatching {
                val bytes = content.parts.getValue(part)
                if (part == SETTINGS) settings(context, prefs, bytes) else take(context, engines, part, bytes)
            }.onFailure { Journal.w(TAG, "Élément non restauré : $part (${it.message})") }
        }
    }

    /** Writes everything beside. Returns the parts that a phone whose Keystore does not work cannot keep there: handed over at once. */
    internal fun stage(context: Context, engines: Engines, content: BackupContent, keepOwn: Boolean): List<String> {
        val staged = staged(context)
        staged.clear()
        val seals = staged.canSeal()
        val direct = if (seals) emptyList() else content.parts.keys.filter { it in KEPT }
        try {
            val own = OwnDownloads(engines, content.names, keepOwn)
            (content.names - own.states - direct).forEach(RestoreParts(staged, content, seals, own.torrents)::stage)
            // RS-71: merged into the index of this phone, while its engine still runs
            content.open(Backups.INDEX_PART)?.let { saved ->
                runCatching { Backups.restoreIndex(context, engines, saved) }
                    .onSuccess { Journal.i(TAG, "Index des torrents restauré : $it torrent(s)") }
                    .onFailure {
                        Journal.w(TAG, "Index des torrents non restauré", it)
                        staged.miss(Backups.INDEX_PART)
                    }
            }
            staged.ready()
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            staged.clear()
            Journal.w(TAG, "Restauration abandonnée, rien n'a changé", e)
            throw java.io.IOException(appText(R.string.panne_restauration_rien, e.message ?: e.javaClass.simpleName), e)
        }
        return direct
    }

    /** The parts of [names] that tell the progress of a download of this phone. */
    internal fun ownStates(names: Set<String>, emule: Set<String>, torrents: Set<String>): Set<String> = names.filterTo(HashSet()) { name ->
        val id = name.substringAfterLast('/').substringBeforeLast('.')
        when (name.substringAfter('/').substringBeforeLast('/')) {
            "ed2k/resume", "ed2k/downloads" -> id in emule
            "bittorrent/resume" -> id in torrents
            else -> false
        }
    }

    /** At the start of the app, before any store reads its file. */
    fun putFilesBack(context: Context, prefs: Prefs) {
        val staged = staged(context)
        if (!staged.isReady) return
        // a full storage may stop one of these: the files, only moved, are put in place all the same
        runCatching { HandoverArrival.keepArrived(context) }.onFailure { Journal.w(TAG, "Fichiers reçus non notés", it) }
        prefs.commitWrites = true
        try {
            runCatching { staged.give(SETTINGS) { settings(context, prefs, it) } }.onFailure { Journal.w(TAG, "Réglages à reprendre au prochain démarrage", it) }
        } finally {
            prefs.commitWrites = false
        }
        // a sealed file of this phone that does not open is never lost, whatever replaces it
        staged.placeFiles { f -> if (PrivateStore.isSealed(f) && PrivateStore.readBytes(f) == null) PrivateStore.keepUnreadable(f) }
    }

    /** Then what the engines and stores take in themselves, before anything starts. */
    fun putRestBack(context: Context, engines: Engines) {
        val staged = staged(context)
        if (!staged.isReady) {
            staged.clear()
            return
        }
        val missing = runCatching {
            (KEPT - SETTINGS).forEach { part -> staged.give(part) { take(context, engines, part, it) } }
            staged.finish()
        }.onFailure { Journal.w(TAG, "Restauration arrêtée", it) }.getOrNull()
        if (missing == null) {
            Journal.w(TAG, "Restauration à finir au prochain démarrage")
            BackupNotices.restoreWaits(context)
            return
        }
        Journal.i(TAG, "Sauvegarde restaurée, ${missing.size} élément(s) non repris" + if (missing.isEmpty()) "" else " : ${missing.joinToString()}")
        BackupNotices.restored(context, missing)
    }

    private fun settings(context: Context, prefs: Prefs, bytes: ByteArray) =
        SavedSettings.restore(context, prefs, Json.parseToJsonElement(String(bytes)) as JsonObject)

    private fun take(context: Context, engines: Engines, part: String, bytes: ByteArray) {
        when (part) {
            IDENTITY -> engines.ed2k.importIdentity(String(bytes))
            VIRUSTOTAL -> engines.fileKeys.virusTotal = String(bytes)
            SEEDBOX -> restoreSeedboxes(context, org.json.JSONArray(String(bytes)))
        }
    }

    private fun restoreSeedboxes(context: Context, saved: org.json.JSONArray) {
        val store = SeedboxStore.shared(context)
        val unknown = (0 until saved.length()).map(saved::getJSONObject).filter { o ->
            val kind = runCatching { SeedboxKind.valueOf(o.getString("kind")) }.getOrNull()
            if (kind != null) {
                store.save(
                    SeedboxConfig(
                        o.getString("id"), o.getString("name"), kind, o.getString("url"), o.optString("username"), o.optString("secret"),
                        SendOptions(o.optString("folder"), o.optString("label"), o.optBoolean("paused"), o.optBoolean("sequential")),
                        certPin = o.optString("pin"),
                        notifyFinished = o.optBoolean("notify"),
                    ),
                )
            }
            kind == null
        }
        check(unknown.isEmpty()) { "${unknown.size} seedbox d'un type inconnu" }
    }
}

/** The settings of a backup, put back. */
private object SavedSettings {
    /**
     * The settings of the backup, except the folders: a folder chosen on another phone (an
     * address « content:// ») means nothing here, so this phone's own choice is kept.
     */
    fun restore(context: Context, prefs: Prefs, saved: JsonObject) {
        val granted = runCatching { context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet() }.getOrDefault(emptySet())
        // OA-92: a backup made before a reorganisation (bar, opening page) goes through the same
        // one-time moves as settings stored on the phone, at once rather than at the next launch
        prefs.update { cur -> fr.lillite.partage.migrate(prefs.fromJson(ownFolders(saved, prefs.toJson(cur), granted))) }
    }

    private fun ownFolders(saved: JsonElement, mine: JsonElement?, granted: Set<String>): JsonElement = when {
        saved is JsonObject -> JsonObject(saved.mapValues { (k, v) -> ownFolders(v, (mine as? JsonObject)?.get(k), granted) })
        saved is JsonArray -> JsonArray(saved.filterNot { foreign(it, granted) })
        foreign(saved, granted) -> mine ?: JsonPrimitive("")
        else -> saved
    }

    private fun foreign(e: JsonElement, granted: Set<String>) =
        e is JsonPrimitive && e.isString && e.content.startsWith("content://") && e.content !in granted
}
