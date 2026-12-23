package fr.lillite.partage.find

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.MainViewModel
import fr.lillite.partage.R
import fr.lillite.partage.WhatsNew
import fr.lillite.partage.core.Format
import fr.lillite.partage.core.find.FindEntry
import fr.lillite.partage.core.find.FindIndex
import fr.lillite.partage.core.find.FindKind
import fr.lillite.partage.core.find.FindSynonyms
import fr.lillite.partage.i18n.AppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * OA-35: the index of the universal search, built once off the main thread and kept while the app
 * runs; each part (transfers, friends, wishes…) is replaced alone when it changes. Kept by the
 * activity, so opening the search again finds it ready.
 */
class FindModel(application: Application) : AndroidViewModel(application) {
    private val _index = MutableStateFlow(FindIndex.EMPTY)
    val index: StateFlow<FindIndex> = _index.asStateFlow()

    /** The static parts are read (false while the first build runs). */
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    /** OA-31: the full state of the machine for the lines of « Tous les réseaux » (null until read). */
    private val _net = MutableStateFlow<fr.lillite.partage.networks.NetContext?>(null)
    val net: StateFlow<fr.lillite.partage.networks.NetContext?> = _net.asStateFlow()

    private var started = false

    /** Lot L3: the file of the settings index last read, in the language of the app (reglages-en.tsv in English). */
    private var settingsFile = ""
    private val settingsLock = Any()

    private fun settingsFileNow(): String =
        AppLanguage.wrap(getApplication<Application>()).resources.getString(R.string.partout_index_reglages)

    /**
     * The settings of the app in its language; read again only when the language changed since the
     * last read. One read at a time, so two quick changes of language cannot leave the older file.
     */
    private fun putSettings() {
        synchronized(settingsLock) {
            val name = settingsFileNow()
            if (name != settingsFile) {
                put("settings", AppFind.settings(AppFind.parseSettings(asset(name))))
                settingsFile = name
            }
        }
    }

    private fun put(part: String, entries: List<FindEntry>) = _index.update { it.withPart(part, entries) }

    private fun asset(name: String): String =
        runCatching { getApplication<Application>().assets.open(name).bufferedReader().use { it.readText() } }.getOrDefault("")

    /**
     * Starts the index the first time; each time the search opens, the parts read on demand
     * (Mes fichiers, the rules of the Flux) are read again.
     */
    fun start(vm: MainViewModel) {
        if (!started) {
            started = true
            viewModelScope.launch(Dispatchers.Default) {
                _index.update { it.withSynonyms(FindSynonyms.parse(asset(SYNONYMS))) }
                put("pages", (AppFind.pages() + legacyPages()).distinctBy { it.id })
                putSettings()
                put("bt", AppFind.btSettings())
                put("networks", AppFind.networks())
                put("glossary", AppFind.glossary())
                put("news", AppFind.news(WhatsNew.read(getApplication())))
                _ready.value = true
            }
            follow(vm.transfers, "transfers") { list ->
                list.map { t ->
                    val kind = if (t.network == fr.lillite.partage.core.NetworkId.BITTORRENT) "BITTORRENT" else "EMULE"
                    FindEntry("tr:$kind:" + t.id, FindKind.TRANSFER, t.name, listOf(t.network.label), Format.size(t.totalBytes))
                }
            }
            follow(vm.btHistory, "history") { list ->
                list.map { h -> FindEntry("hist:" + h.id, FindKind.HISTORY, h.name.ifBlank { h.id }, listOf("BitTorrent", "Historique"), Format.size(h.size)) }
            }
            follow(vm.sharedFiles, "shared") { list ->
                list.map { f -> FindEntry("shared:" + f.known.name, FindKind.SHARED, f.known.name, listOf("eMule", "Fichiers partagés"), Format.size(f.known.size)) }
            }
            follow(vm.friends, "friends") { list ->
                // the user hash first: a friend whose address changed still opens their conversation
                list.map { f ->
                    FindEntry(
                        "friend:" + f.key + "|" + f.host + ":" + f.port, FindKind.FRIEND, f.shown, listOf("eMule", "Amis"),
                        f.group.ifBlank { f.host + ":" + f.port }, listOf(f.name, f.alias, f.group),
                    )
                }
            }
            // OA-34: only the names of the conversations: their texts are searched when asked, unless locked (CF-78)
            follow(vm.conversations, "conversations") { list ->
                list.map { c -> FindEntry("conv:" + c.key, FindKind.CONVERSATION, c.name, listOf("eMule", "Messagerie")) }
            }
            follow(vm.wishes, "wishes") { list ->
                list.map { w -> FindEntry("wish:" + w.id, FindKind.WISH, w.text, listOf("Recherche", "Liste de souhaits")) }
            }
            follow(vm.savedSearches, "saved") { list ->
                list.map { s -> FindEntry("saved:" + s.id, FindKind.SAVED_SEARCH, s.text, listOf("Recherche", "Recherches enregistrées")) }
            }
        } else {
            // The app was put in another language (Apparence) since the index was made: its settings follow.
            viewModelScope.launch(Dispatchers.Default) { putSettings() }
        }
        viewModelScope.launch(Dispatchers.IO) {
            _net.value = runCatching { fr.lillite.partage.networks.EnginesProbe(vm).context(vm.settings.value) }.getOrNull()
        }
        viewModelScope.launch(Dispatchers.IO) {
            put("rules", runCatching { vm.engines.fluxRules.settings.rules }.getOrDefault(emptyList()).map { r ->
                FindEntry("rule:" + r.id, FindKind.FEED_RULE, r.name, listOf("Flux", "Gestion des flux et règles"), r.accept)
            })
            put("files", runCatching { vm.library() }.getOrDefault(emptyList()).map { f ->
                FindEntry("file:" + f.file.path, FindKind.FILE, f.name, listOf("Mes fichiers"), Format.size(f.size))
            })
        }
    }

    /** A part that follows a list of the app, mapped off the main thread, replaced only when it changes. */
    private fun <T> follow(flow: Flow<List<T>>, part: String, map: (List<T>) -> List<FindEntry>) {
        viewModelScope.launch(Dispatchers.Default) {
            flow.map { runCatching { map(it) }.getOrDefault(emptyList()) }.distinctUntilChanged().collect { put(part, it) }
        }
    }

    /** The main pages by their title in the list of Réglages (CF-58), kept with the register's. */
    private fun legacyPages(): List<FindEntry> = fr.lillite.partage.ui.PAGES.map { (title, route) ->
        FindEntry("route:$route", FindKind.PAGE, title, AppFind.placeOf(route).ifEmpty { listOf("Réglages") })
    }

    companion object {
        /** OA-32: the words that mean the same, in French and English. */
        const val SYNONYMS = "synonymes-recherche.txt"
    }
}
