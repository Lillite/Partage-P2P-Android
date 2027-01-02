package fr.lillite.partage

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.feed.FeedFilter
import fr.lillite.partage.core.feed.FeedFolder
import fr.lillite.partage.core.feed.FeedItem
import fr.lillite.partage.core.feed.FeedRows
import fr.lillite.partage.core.feed.FeedSettings
import fr.lillite.partage.core.feed.FeedSort
import fr.lillite.partage.core.feed.FeedSourceInfo
import fr.lillite.partage.core.feed.FeedStore
import fr.lillite.partage.core.feed.FeedView
import fr.lillite.partage.core.feed.Opml
import fr.lillite.partage.i18n.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The Flux screen's state (cahier FX): the items the filter keeps, the sources, the alerts and
 * the user's arrangement. Every read of the store runs off the main thread.
 */
class FeedModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PartageApp
    private val hub get() = app.engines.flux

    private val _filter = MutableStateFlow(FeedFilter())
    val filter: StateFlow<FeedFilter> = _filter.asStateFlow()
    private val _sort = MutableStateFlow(FeedSort.DATE)
    val sort: StateFlow<FeedSort> = _sort.asStateFlow()

    /**
     * The list of the screen (PF-E7: the place of each item, the items read by pages as it
     * scrolls); null while the history is read from disk the first time.
     */
    private val _rows = MutableStateFlow<FeedRows?>(null)
    val rows: StateFlow<FeedRows?> = _rows.asStateFlow()

    /** PF-E7: whether [rows] holds each feed's items together (FX-11), as it was read. */
    private val _rowsBySource = MutableStateFlow(false)
    val rowsBySource: StateFlow<Boolean> = _rowsBySource.asStateFlow()

    /** PF-E7: the pages of [rows] read, the most recently used last; changed under [pageLock] (never the lock of [reload]: the screen takes it). */
    private val pageLock = Any()
    private val pages = LinkedHashMap<Int, List<FeedItem?>>(PAGES_KEPT * 2, LOAD_FACTOR, true)
    private val loading = HashSet<Int>()
    private val _loaded = MutableStateFlow(0)

    /** PF-E7: changes each time a page of [rows] is read, so that the rows waiting for it show it. */
    val loaded: StateFlow<Int> = _loaded.asStateFlow()

    /** PF-E7: the first row on screen, so that a list read again keeps its pages there ready. */
    @Volatile private var around = 0
    private val _settings = MutableStateFlow(FeedSettings())
    val settings: StateFlow<FeedSettings> = _settings.asStateFlow()
    private val _sources = MutableStateFlow<List<FeedSourceInfo>>(emptyList())
    val sources: StateFlow<List<FeedSourceInfo>> = _sources.asStateFlow()
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread.asStateFlow()
    private val _unreadBySource = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadBySource: StateFlow<Map<String, Int>> = _unreadBySource.asStateFlow()
    private val _categories = MutableStateFlow<List<String>>(emptyList())
    val categories: StateFlow<List<String>> = _categories.asStateFlow()
    private val _stats = MutableStateFlow(0 to 0L)
    /** Items kept and bytes on disk (FX-16). */
    val stats: StateFlow<Pair<Int, Long>> = _stats.asStateFlow()
    private val _full = MutableStateFlow(false)

    /** RS-178: the last items were refused for lack of room on the phone. */
    val full: StateFlow<Boolean> = _full.asStateFlow()
    private val _completeness = MutableStateFlow(fr.lillite.partage.core.feed.Completeness(0, 0, 0, 0, 0))

    /** RS-43 measure: the torrents of the Flux whose sources, size and files are known. */
    val completeness: StateFlow<fr.lillite.partage.core.feed.Completeness> = _completeness.asStateFlow()

    // Lot 3: the rules of the Flux (FX-18 to FX-23)
    private val rulesBook get() = app.engines.fluxRules
    private val _rules = MutableStateFlow(fr.lillite.partage.core.feed.RuleSettings())
    val rules: StateFlow<fr.lillite.partage.core.feed.RuleSettings> = _rules.asStateFlow()
    private val _journal = MutableStateFlow<List<fr.lillite.partage.core.feed.DecisionEntry>>(emptyList())
    /** The decision log, newest first (FX-23). */
    val journal: StateFlow<List<fr.lillite.partage.core.feed.DecisionEntry>> = _journal.asStateFlow()

    private var shownVersion = -1L
    private var shownQuery: Pair<FeedFilter, FeedSort>? = null
    private var shownMuted: Set<String> = emptySet()

    private var shownBySource = false

    /** PF-E6: a page of the Flux was on screen, the app in front, at the last reading. */
    private var wasOpen = false

    /** RS-43: when the completeness share was last computed (it reads the whole Flux: every 30 s at most). */
    private var completenessAt = 0L

    /**
     * RS-43: the Flux tab enters ([open]) or leaves the composition. This model lives as long as the
     * activity, so the screen itself says when it is shown; the engines add that the app is in front.
     */
    fun screenShown(open: Boolean) {
        if (open) app.engines.fluxScreens.incrementAndGet() else app.engines.fluxScreens.decrementAndGet()
        // PF-E6: the list is worked out while a page of the Flux is shown: read it now
        if (open) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { reload(force = true) }.onFailure { Journal.w("Flux", it.message ?: "erreur") }
            }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // the store changes when a feed is read (every minute at most): a cheap look every 3 s
            while (true) {
                runCatching { reload() }.onFailure { Journal.w("Flux", "Lecture du Flux : ${it.message}") }
                delay(3_000)
            }
        }
    }

    @Synchronized private fun reload(force: Boolean = false) {
        val store = hub.store
        val query = _filter.value to _sort.value
        _settings.value = hub.book.settings
        _rules.value = rulesBook.settings
        _journal.value = rulesBook.journal()
        // the feeds themselves (added, paused, imported) change without a new item: read each time
        _sources.value = hub.sources()
        val muted = _settings.value.mutedSources
        // PF-E6: the Flux on screen again (its tab opened, the app back in front): its list read anew
        val open = app.engines.fluxScreenOpen
        val opened = open && !wasOpen
        wasOpen = open
        val bySource = _settings.value.grouping == "source"
        val same = store.version == shownVersion && query == shownQuery && muted == shownMuted && bySource == shownBySource
        if (!force && !opened && same) return
        shownVersion = store.version
        shownQuery = query
        shownMuted = muted
        shownBySource = bySource
        // the badge of the tab and the size, always (counted in place)
        _unread.value = store.unread(muted)
        _stats.value = store.size to store.diskBytes
        _full.value = store.full
        // PF-E6: the whole list sorted, its counts per feed and its categories only while a page of the
        // Flux is on screen (it says so, and reads them again when it opens). With the Flux kept forever
        // (hundreds of thousands of items) and new ones every few seconds from the live feed, doing it
        // every 3 s in the background filled the app's memory with lists made and thrown away.
        if (!force && !open) {
            pickInBackground(store, query, muted)
            return
        }
        // PF-E7: the list by pages; the pages around the rows on screen are read before it is shown,
        // so that the rows there never wait for their items when the list is read again
        val rows = store.rows(query.first, query.second, muted, bySource)
        publish(rows, bySource)
        // RS-43: what is on top of the list is enriched first
        app.engines.fluxVisible = rows.load(0, VISIBLE).mapNotNull { it?.key }
        val now = System.currentTimeMillis()
        if (force || now - completenessAt >= 30_000L) {
            completenessAt = now
            _completeness.value = store.completeness()
        }
        _unreadBySource.value = store.unreadBySource()
        _categories.value = store.categories()
    }

    /**
     * RS-43: the enrichment in the background still serves the top of the list first (the newest
     * items), picked without sorting the whole Flux; the words searched are left out here, so that
     * no text of the search is kept in memory while the Flux is not shown.
     */
    private fun pickInBackground(store: FeedStore, query: Pair<FeedFilter, FeedSort>, muted: Set<String>) {
        val background = query.first.copy(text = "")
        app.engines.fluxVisible = store.query(background, query.second, limit = VISIBLE * PICKED)
            .asSequence().filter { store.shown(it, background, muted) }.take(VISIBLE).map { it.key }.toList()
    }

    /** PF-E7: [rows] on screen, with the pages around the rows shown already read. */
    private fun publish(rows: FeedRows, bySource: Boolean) {
        val ready = LinkedHashMap<Int, List<FeedItem?>>()
        val here = around / PAGE
        for (p in (here - 1)..(here + 1)) if (p >= 0 && p * PAGE < rows.size) ready[p] = rows.load(p * PAGE, PAGE)
        synchronized(pageLock) {
            pages.clear()
            pages.putAll(ready)
            loading.clear()
            _rows.value = rows
            _rowsBySource.value = bySource
            _loaded.value++
        }
    }

    /**
     * PF-E7: the item of row [index] of [rows] when its page is read, null until then (its page
     * is asked for, [loaded] changes when it comes) or when [rows] is no longer the list (the
     * screen shows the one it has, a frame behind at most). Never reads the disk: safe on screen.
     */
    fun itemAt(rows: FeedRows, index: Int): FeedItem? {
        if (rows !== _rows.value || index !in 0 until rows.size) return null
        val page = index / PAGE
        val read = synchronized(pageLock) {
            val items = pages[page]
            if (items == null && loading.add(page)) loadPage(rows, page)
            items
        }
        return read?.getOrNull(index - page * PAGE)
    }

    /** PF-E7: page [page] of [rows] read on IO, kept with the last [PAGES_KEPT] pages read. */
    private fun loadPage(rows: FeedRows, page: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val items = runCatching { rows.load(page * PAGE, PAGE) }.getOrNull()
            synchronized(pageLock) {
                loading.remove(page)
                // a list read again meanwhile: this page was of the former one
                if (items == null || _rows.value !== rows) return@launch
                pages[page] = items
                while (pages.size > PAGES_KEPT) pages.remove(pages.keys.first())
                _loaded.value++
            }
        }
    }

    /** PF-E7: the first row on screen (the list read again keeps its pages there ready). */
    fun showing(first: Int) {
        around = first
    }

    /** PF-E7: the items of [keys] (those chosen by a long press), read from the Flux. */
    suspend fun itemsOf(keys: Collection<String>): List<FeedItem> =
        kotlinx.coroutines.withContext(Dispatchers.IO) { keys.mapNotNull { hub.store.get(it) } }

    private fun work(f: () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { f(); reload(force = true) }.onFailure { Journal.w("Flux", it.message ?: "erreur") }
        runCatching { FluxWidget.refresh(app, force = false) } // FX-25: read states and counts on the home screen too
    }

    fun setFilter(f: FeedFilter) { _filter.value = f; work { } }
    fun setSort(s: FeedSort) { _sort.value = s; work { } }
    fun search(text: String) = setFilter(_filter.value.copy(text = text))

    fun markRead(keys: Collection<String>, read: Boolean = true) = work { hub.store.markRead(keys, read) }
    fun markAllRead(olderThanDays: Int = 0) = work {
        hub.store.markAllRead(_filter.value, if (olderThanDays > 0) System.currentTimeMillis() - olderThanDays * 86_400_000L else 0, hub.book.settings.mutedSources)
    }
    fun setFavorite(keys: Collection<String>, on: Boolean) = work { hub.store.change(keys) { it.copy(favorite = on) } }
    fun setLater(keys: Collection<String>, on: Boolean) = work { hub.store.change(keys) { it.copy(later = on) } }
    fun setHidden(keys: Collection<String>, on: Boolean) = work { hub.store.setHidden(keys, on) }

    /** A shorter keeping takes effect at once (FX-16). */
    fun updateSettings(f: (FeedSettings) -> FeedSettings) = work { hub.book.update(f); hub.purge() }

    /** « Me prévenir quand ça sort » (FX-3). */
    fun addAlert(text: String, name: String = text) = work { hub.book.addAlert(text, name, _filter.value) }
    fun removeAlert(id: Long) = work { hub.book.removeAlert(id) }
    /**
     * FX-24: « Suivre dans le Flux » from Recherche: the search's words become an alert on what
     * every feed brings (no filter of the Flux kept). Nothing is asked to any site.
     */
    fun followSearch(text: String, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val t = text.trim()
        val msg = if (t.isEmpty()) appText(R.string.uy_feedmodel_rien_suivre) else if (hub.book.settings.alerts.any { it.text.equals(t, ignoreCase = true) }) appText(R.string.uy_feedmodel_deja_suivi_flux, t)
        else { hub.book.addAlert(t, t, FeedFilter()); reload(force = true); appText(R.string.uy_feedmodel_suivi_flux_seras, t) }
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    fun setAlert(id: Long, on: Boolean) = work { hub.book.setAlert(id, on) }

    /** Opens an alert: its search in the list, its « new » marks forgotten. */
    fun openAlert(id: Long) = work {
        val a = hub.book.settings.alerts.firstOrNull { it.id == id } ?: return@work
        _filter.value = a.filter()
        hub.book.alertOpened(id)
    }

    fun saveView(name: String) = updateSettings { s -> s.copy(views = s.views.filterNot { it.name == name } + FeedView(name, _filter.value, _sort.value.name)) }
    fun openView(v: FeedView) {
        _filter.value = v.filter
        _sort.value = runCatching { FeedSort.valueOf(v.sort) }.getOrDefault(FeedSort.DATE)
        work { }
    }
    fun removeView(name: String) = updateSettings { s -> s.copy(views = s.views.filterNot { it.name == name }) }

    fun mute(source: String, on: Boolean) = updateSettings { s -> s.copy(mutedSources = if (on) s.mutedSources + source else s.mutedSources - source) }
    fun addFolder(name: String) = updateSettings { s -> if (name.isBlank() || s.folders.any { it.name == name }) s else s.copy(folders = s.folders + FeedFolder(name.trim())) }
    fun removeFolder(name: String) = updateSettings { s -> s.copy(folders = s.folders.filterNot { it.name == name }) }
    fun moveFolder(name: String, by: Int) = updateSettings { s ->
        val i = s.folders.indexOfFirst { it.name == name }
        val to = i + by
        if (i < 0 || to !in s.folders.indices) s else s.copy(folders = s.folders.toMutableList().apply { add(to, removeAt(i)) })
    }
    /** Puts [source] in [folder] (null: out of every folder). */
    fun setFolder(source: String, folder: String?) = updateSettings { s ->
        s.copy(folders = s.folders.map { f -> if (f.name == folder) f.copy(sources = (f.sources - source) + source) else f.copy(sources = f.sources - source) })
    }

    /** FX-26: an origin of the live feed (DHT, Kad, sites…) in the Flux or not; none by default. */
    fun setLive(origin: String, on: Boolean) = updateSettings { s ->
        if (on) s.copy(liveOrigins = s.liveOrigins + origin, liveSince = s.liveSince + (origin to System.currentTimeMillis()))
        else s.copy(liveOrigins = s.liveOrigins - origin, liveSince = s.liveSince - origin)
    }

    /** FX-13: what [url] gives, read once, before it is added; the answer comes back on the main thread. */
    fun preview(url: String, account: Boolean, done: (Result<fr.lillite.partage.search.RssAutomation.Preview>) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val r = runCatching { app.engines.rss.preview(url, account) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(r) }
    }

    /**
     * FX-13: adds the feed (an address with a key is sealed by the Keystore, read with care and never
     * downloads by itself), optionally in a folder, then reads it.
     */
    fun addFeed(url: String, name: String, account: Boolean, folder: String?, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val msg = runCatching {
            val f = app.engines.rss.addFeed(url, name, account = account || fr.lillite.partage.search.RssAutomation.looksPrivate(url))
            if (folder != null) hub.book.update { s -> s.copy(folders = s.folders.map { if (it.name == folder) it.copy(sources = it.sources - f.url + f.url) else it }) }
            // A private feed was just read for its preview: it waits for its turn (care floor), never read twice in a row.
            if (!app.engines.rss.isPrivate(f)) runCatching { app.engines.checkRss() }
            appText(R.string.uy_feedmodel_flux_ajoute, f.name)
        }.getOrElse { appText(R.string.uy_feedmodel_ajout_impossible, it.message) }
        reload(force = true)
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    /**
     * RS-24: a BEP 46 link read in the Flux only: each version its publisher points it at becomes an
     * item, nothing is downloaded. Read within a minute, then at the pace of the followed links.
     */
    fun addMutable(magnet: String, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val msg = when (app.engines.addFluxMutable(magnet)) {
            Engines.FluxMutableAdd.ADDED -> appText(R.string.flux_mutable_ajoute)
            Engines.FluxMutableAdd.ADDED_BT_OFF -> appText(R.string.flux_mutable_ajoute_bt_coupe)
            Engines.FluxMutableAdd.ALREADY_IN_FLUX -> appText(R.string.flux_mutable_deja_flux)
            Engines.FluxMutableAdd.ALREADY_FOLLOWED -> appText(R.string.flux_mutable_deja_suivi)
            Engines.FluxMutableAdd.NOT_A_LINK -> appText(R.string.flux_mutable_pas_un_lien)
        }
        reload(force = true)
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    /** RS-24: the Flux stops reading the BEP 46 link [sourceId]; what it brought stays in the history. */
    fun removeMutable(sourceId: String) = viewModelScope.launch(Dispatchers.IO) {
        app.engines.removeFluxMutable(sourceId.removePrefix(fr.lillite.partage.core.feed.FeedMutable.sourceId("")))
        reload(force = true)
    }

    /**
     * RS-24: the user chose to download it too: the link is followed in BitTorrent › Outils ›
     * Torrents mutables (its torrent added, each new version by the link's choice).
     */
    fun followMutable(sourceId: String, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val key = sourceId.removePrefix(fr.lillite.partage.core.feed.FeedMutable.sourceId(""))
        val l = hub.book.settings.mutableLinks.firstOrNull { it.key == key }
        val link = l?.let { fr.lillite.partage.bittorrent.mutable.MutableLink.parse(it.magnet) }
        val msg = if (link == null) appText(R.string.flux_mutable_pas_un_lien) else runCatching {
            val sub = app.engines.torrent.mutables.subscribe(link)
            // followed now: BitTorrent reads it, the Flux shows it from there (one subscription, never two)
            app.engines.removeFluxMutable(key)
            if (sub.torrentId.isEmpty()) appText(R.string.lf_mutable_attente) else appText(R.string.lf_mutable_suivi_ok)
        }.getOrElse { appText(R.string.uy_feedmodel_ajout_impossible, it.message) }
        reload(force = true)
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    private val _followedMutables = MutableStateFlow<Set<String>>(emptySet())

    /** RS-24: the keys of the BEP 46 links followed in BitTorrent, read off the main thread. */
    val followedMutables: StateFlow<Set<String>> = _followedMutables.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.engines.torrent.mutables.subscriptions.collect { list -> _followedMutables.value = list.mapTo(HashSet()) { it.key } } }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    /**
     * RS-178: the items of each source, the largest first, read off the main thread when the
     * settings of the Flux open (a count over every provenance, never on each refresh).
     */
    suspend fun sourceParts(): List<Pair<String, Int>> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val names = _sources.value.associate { it.id to it.name }
        hub.store.countBySource().entries.sortedByDescending { it.value }.map { (names[it.key] ?: it.key) to it.value }
    }


    fun clearHistory() = work {
        if (!hub.store.clear()) viewModelScope.launch {
            android.widget.Toast.makeText(app, appText(R.string.panne_flux_vider), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    // DG-18 à DG-21 : les flux prêts à l'emploi
    private val _recommended = MutableStateFlow<List<fr.lillite.partage.search.FluxRecommandes.Entry>>(emptyList())
    /** Le catalogue des flux prêts à l'emploi (sites publics activés dans la Recherche, Internet Archive). */
    val recommended: StateFlow<List<fr.lillite.partage.search.FluxRecommandes.Entry>> = _recommended.asStateFlow()

    /** Lit le catalogue hors du fil principal (la liste des sites est sur le disque). */
    fun loadRecommended() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { _recommended.value = FluxDefaults.catalog(app.engines) }
            .onFailure { Journal.w("Flux", "Flux prêts à l'emploi : ${it.message}") }
    }

    /** Ajoute ces flux du catalogue puis les lit aussitôt ; [entries] vide = les flux de contenu libre. */
    fun addRecommended(entries: List<fr.lillite.partage.search.FluxRecommandes.Entry>, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val msg = runCatching {
            val e = app.engines
            val list = entries.ifEmpty { fr.lillite.partage.search.FluxRecommandes.freeOf(FluxDefaults.catalog(e)) }
            val n = FluxDefaults.add(e, list)
            if (n > 0) runCatching { e.checkRss() }
            when {
                list.isEmpty() -> appText(R.string.uy_feedmodel_aucun_flux_pret)
                n == 0 -> if (list.size > 1) appText(R.string.uy_feedmodel_deja_suivis) else appText(R.string.uy_feedmodel_deja_suivi)
                !app.prefs.settings.value.bittorrent -> appText(R.string.uy_feedmodel_flux_ajoute_ils, n)
                else -> appText(R.string.uy_feedmodel_flux_ajoute_leurs, n)
            }
        }.getOrElse { appText(R.string.uy_feedmodel_ajout_impossible, it.message) }
        reload(force = true)
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    /** FX-18: saves a rule (a new one when its id is 0). */
    fun saveRule(rule: fr.lillite.partage.core.feed.FluxRule) = work { rulesBook.save(rule) }
    fun removeRule(id: Long) = work { rulesBook.remove(id) }
    fun setRuleEnabled(id: Long, on: Boolean) = work { rulesBook.update { s -> s.copy(rules = s.rules.map { if (it.id == id) it.copy(enabled = on) else it }) } }
    /** FX-19 */
    fun saveProfile(p: fr.lillite.partage.core.feed.QualityProfile) = work { rulesBook.saveProfile(p) }
    fun removeProfile(name: String) = work { rulesBook.removeProfile(name) }
    fun clearJournal() = work { rulesBook.clearJournal() }

    private var previewJob: kotlinx.coroutines.Job? = null

    /**
     * FX-21: what [rule] would take or refuse among the items already received, and why
     * (most recent first, [limit] at most). Nothing is downloaded nor written to the log.
     */
    fun previewRule(rule: fr.lillite.partage.core.feed.FluxRule, limit: Int = 200, done: (List<Pair<FeedItem, fr.lillite.partage.core.feed.RuleDecision>>) -> Unit) {
        previewJob?.cancel()
        previewJob = viewModelScope.launch(Dispatchers.IO) {
            delay(250) // typing: only the last state is worked out
            val have = app.engines.fluxHave()
            // the 2 000 latest items: enough to judge a rule, fast while typing
            val job = coroutineContext[kotlinx.coroutines.Job]
            val r = rulesBook.preview(rule, hub.store.query(FeedFilter(), FeedSort.DATE, limit = 2_000), have, active = { job?.isActive != false }).take(limit)
            if (job?.isActive == false) return@launch
            kotlinx.coroutines.withContext(Dispatchers.Main) { done(r) }
        }
    }

    /** FX-10 + FX-18: a rule of the Flux drafted from an item: its name and quality. */
    private val _ruleDraft = MutableStateFlow<fr.lillite.partage.core.feed.FluxRule?>(null)
    /** The rule open in the editor (FX-18), null when none. */
    val ruleDraft: StateFlow<fr.lillite.partage.core.feed.FluxRule?> = _ruleDraft.asStateFlow()
    fun editRule(rule: fr.lillite.partage.core.feed.FluxRule?) { _ruleDraft.value = rule }

    fun draftFrom(item: FeedItem): fr.lillite.partage.core.feed.FluxRule {
        val info = fr.lillite.partage.core.feed.ReleaseInfo.parse(item.title)
        val base = baseTitle(item.title).ifBlank { item.title.take(60) }
        return fr.lillite.partage.core.feed.FluxRule(
            id = 0, name = base.take(60), accept = "\"$base\"",
            resolutions = setOfNotNull(info.resolution), networks = setOf(item.network),
        )
    }

    /** Reads the feeds now (their anti-overload rules still apply) and takes the new items in. */
    fun refresh() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { app.engines.checkRss(force = true) }
        reload(force = true)
    }

    /** FX-14: the feeds of an OPML file chosen with the system picker; folders kept. Returns how many were added. */
    fun importOpml(uri: Uri, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val msg = runCatching {
            val text = app.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
            val feeds = Opml.parse(text).filter { it.url.startsWith("https://") || it.url.startsWith("http://") }
            val rss = app.engines.rss
            val known = rss.feeds.flatMap { listOfNotNull(it.url, rss.realUrl(it)) }.toSet()
            val added = feeds.filter { it.url !in known }
            // Through addFeed: an address with a key is sealed by the Keystore, never kept in clear.
            val refs = added.associate { it.url to rss.addFeed(it.url, it.title).url }
            hub.book.update { s ->
                var folders = s.folders
                added.filter { it.folder != null }.groupBy { it.folder!! }.forEach { (name, list) ->
                    val ids = list.mapNotNull { refs[it.url] }
                    folders = if (folders.any { it.name == name }) folders.map { f -> if (f.name == name) f.copy(sources = f.sources + ids) else f }
                    else folders + FeedFolder(name, ids)
                }
                s.copy(folders = folders)
            }
            appText(R.string.uy_feedmodel_flux_importe, added.size) + if (feeds.size > added.size) appText(R.string.uy_feedmodel_deja_present, feeds.size - added.size) else ""
        }.getOrElse { appText(R.string.uy_feedmodel_fichier_opml_illisible, it.message) }
        reload(force = true)
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    /**
     * FX-14: the feeds written to an OPML file chosen with the system picker. Personal feeds of
     * private trackers (sealed address) and connected sites are never written out.
     */
    fun exportOpml(uri: Uri, done: (String) -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        val msg = runCatching {
            val folders = hub.book.settings.folders
            val (personal, plain) = app.engines.rss.feeds.filter { !it.url.startsWith("site:") }
                .partition { app.engines.rss.isPrivate(it) || personalFeed(it.url) }
            val feeds = plain.map { f -> Opml.Feed(f.name, f.url, folders.firstOrNull { f.url in it.sources }?.name) }
            app.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Opml.write(feeds).toByteArray()) }
            appText(R.string.uy_feedmodel_flux_exporte, feeds.size) +
                if (personal.isNotEmpty()) appText(R.string.uy_feedmodel_flux_personnel_laisse, personal.size) else ""
        }.getOrElse { appText(R.string.uy_feedmodel_export_impossible, it.message) }
        kotlinx.coroutines.withContext(Dispatchers.Main) { done(msg) }
    }

    /**
     * « Créer une règle à partir de ce titre » (FX-10): the title without its episode, year and
     * quality, as the words a rule must contain. Returns the rule's name.
     */
    fun ruleFrom(item: FeedItem): String {
        val base = baseTitle(item.title)
        val rss = app.engines.rss
        val name = base.take(60).ifBlank { item.title.take(60) }
        if (rss.rules.none { it.name == name }) {
            rss.setRules(rss.rules + fr.lillite.partage.search.RssRule(name = name, mustContain = base, feeds = item.sourceIds))
        }
        return name
    }

    companion object {
        /**
         * A personal feed: its address carries a key of the user's account (passkey, apikey,
         * token…), or it is a sealed private feed or a connected site. Never exported (FX-14).
         */
        fun personalFeed(url: String): Boolean =
            url.startsWith("scelle:") || url.startsWith("site:") ||
                Regex("(?i)[?&;/](passkey|pass_key|torrent_pass|apikey|api_key|api|key|token|auth|authkey|rsskey|rss_key|secret|uid|sid|hash|pid|cookie)=").containsMatchIn(url) ||
                Regex("(?i)/[0-9a-f]{32}/?").containsMatchIn(url)

        /** « The.Show.S02E05.1080p.WEB » → « The Show ». */
        fun baseTitle(title: String): String {
            // dots as spaces, a leading [team] tag of fansubs gone
            val t = title.replace(Regex("[._]"), " ").replace(Regex("^\\s*\\[[^\\]]*\\]\\s*"), "")
            val cut = Regex("(?i)\\b(S\\d{1,2}E\\d{1,3}|S\\d{1,2}\\b|\\d{1,2}x\\d{2,3}|19\\d{2}|20\\d{2}|2160p|1080[pi]|720p|480p|complete|integrale|saison|season)\\b").find(t)?.range?.first
            return (if (cut != null && cut > 0) t.substring(0, cut) else t).replace(Regex("[\\[\\](){}-]+"), " ").replace(Regex("\\s+"), " ").trim()
        }
    }
}

/** RS-43: the items enriched first, on top of the list. */
private const val VISIBLE = fr.lillite.partage.core.feed.FeedEnrich.VISIBLE

/** PF-E6: items picked for [VISIBLE] while the Flux is not shown, some of them masked from the list. */
private const val PICKED = 4

/** PF-E7: rows of the list read at once. */
private const val PAGE = 100

/** PF-E7: pages kept read (the screen and around it). */
private const val PAGES_KEPT = 8
private const val LOAD_FACTOR = 0.75f
