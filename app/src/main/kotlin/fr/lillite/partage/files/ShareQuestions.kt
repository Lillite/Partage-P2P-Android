package fr.lillite.partage.files

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.PartageApp
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.PersonalFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** CM-3: the question asked before personal documents are shared, and what each answer changes. */
class ShareQuestions(private val app: PartageApp, private val scope: CoroutineScope) {
    enum class Why { NEW_FOLDER, SUBFOLDERS, REVIEW }

    /** [found] null: the folders are being read. [release]: the access Android gave goes back on « Annuler ». */
    data class Ask(val why: Why, val places: Set<String>, val found: PersonalFiles.Found?, val release: Boolean = false)

    private val _ask = MutableStateFlow<Ask?>(null)
    val ask: StateFlow<Ask?> = _ask.asStateFlow()
    private var reading: Job? = null

    private val emule get() = app.prefs.settings.value.emule

    /** A folder picked with Android's picker: read first, shared only after the answer when it holds personal documents. */
    fun addFolder(uri: Uri): Boolean {
        val tree = uri.toString()
        val known = hasAccess(uri)
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.onFailure { return false }
        if (tree in emule.shareFolders) {
            app.engines.ed2k.rescanShared() // its access may just have come back
            return true
        }
        read(Ask(Why.NEW_FOLDER, setOf(tree), null, release = !known), emule.shareSubfolders)
        return true
    }

    /** « Sous-dossiers »: the folders whose personal documents are not held back are read with them first. */
    fun setSubfolders(on: Boolean) {
        val open = emule.shareFolders.filter { it !in emule.shareHeld }.toSet()
        if (!on || open.isEmpty()) change { it.copy(shareSubfolders = on) } else read(Ask(Why.SUBFOLDERS, open, null), subfolders = true)
    }

    /** Asks again for a folder already shared (the warning, « Changer »). */
    fun review(places: Map<String, ShareGuard.Place>) {
        val found = places.values.fold(PersonalFiles.Found()) { a, p ->
            PersonalFiles.Found(a.count + p.found.count, a.kinds + p.found.kinds, (a.examples + p.found.examples).take(4))
        }
        if (places.isNotEmpty()) _ask.value = Ask(Why.REVIEW, places.keys, found)
    }

    private fun read(ask: Ask, subfolders: Boolean) {
        reading?.cancel()
        _ask.value = ask
        reading = scope.launch {
            val found = withContext(Dispatchers.IO) {
                var found = PersonalFiles.Found()
                app.engines.safShares.list(ask.places.toList(), subfolders, app.engines.shareExclude()) { _, folder, name ->
                    PersonalFiles.kindOf(name, folder)?.let { found = found.plus(name, it) }
                    ensureActive() // « Annuler » stops the reading of a big folder
                    false
                }
                found
            }
            if (_ask.value !== ask) return@launch
            _ask.value = ask.copy(found = found)
            // nothing personal: no question, and what would come later is held back
            if (found.count == 0) answer(whole = ask.why == Why.SUBFOLDERS)
        }
    }

    /** The answer to the window: [whole] shares the personal documents too, otherwise they stay private. */
    fun answer(whole: Boolean) {
        val a = _ask.value ?: return
        _ask.value = null
        // folders with nothing personal keep the choice they had
        val quiet = a.why == Why.SUBFOLDERS && a.found?.count == 0
        change { e -> applied(e, a, whole, keepChoices = quiet) }
        Journal.i("eMule", "Documents personnels de ${a.places.size} dossier(s) (${a.found?.count ?: 0}) : " + if (whole) "partagés" else "gardés privés")
    }

    fun cancel() {
        val a = _ask.value ?: return
        reading?.cancel()
        _ask.value = null
        if (a.release) a.places.forEach { release(it.toUri()) }
    }

    private fun change(f: (EmuleSettings) -> EmuleSettings) {
        app.prefs.update { it.copy(emule = f(it.emule)) }
        app.engines.ed2k.rescanShared()
    }

    private fun hasAccess(uri: Uri) = app.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private fun release(uri: Uri) = runCatching { app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }

    companion object {
        /** The settings once [a] is answered. */
        fun applied(e: EmuleSettings, a: Ask, whole: Boolean, keepChoices: Boolean = false): EmuleSettings {
            val chosen = when {
                keepChoices -> e
                whole -> e.copy(shareHeld = e.shareHeld - a.places, shareWhole = (e.shareWhole + a.places).distinct())
                else -> e.copy(shareWhole = e.shareWhole - a.places, shareHeld = (e.shareHeld + a.places).distinct())
            }
            return when (a.why) {
                Why.NEW_FOLDER -> chosen.copy(shareFolders = (e.shareFolders + a.places).distinct())
                Why.SUBFOLDERS -> chosen.copy(shareSubfolders = true)
                Why.REVIEW -> chosen
            }
        }

        /** The settings without the shared folder [tree]. */
        fun removed(e: EmuleSettings, tree: String) =
            e.copy(shareFolders = e.shareFolders - tree, shareHeld = e.shareHeld - tree, shareWhole = e.shareWhole - tree)
    }
}
