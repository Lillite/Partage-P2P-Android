package fr.lillite.partage.search.trackers

/**
 * Every tracker that Prowlarr codes by hand rather than describes in a file, ported here. Not
 * listed, on purpose: Newznab and NZBIndex (Usenet, another network), and the generic Torznab, RSS
 * and TorrentPotato readers (the app has its own, under « Ajouter une source »), and Headphones VIP
 * (Usenet). Knaben, Torrents-CSV and SubsPlease are already built in.
 */
object NativeTrackers {
    val ALL: List<NativeTracker> = Gazelle.ALL + Avistaz.ALL + Unit3d.ALL + listOf(
        PassThePopcorn, BroadcasTheNet, HDBits, BeyondHD, MTeamTp, Nebulance, GazelleGames, AnimeBytes, MyAnonamouse, RetroFlix,
        TorrentSyndikat, SceneHD, IPTorrents, TorrentDay, SpeedCD, BakaBT, PreToMe, XSpeeds, Libble, Uniotaku, NorBits, ImmortalSeed,
        RevolutionTT, TorrentBytes, BitHDTV, Shazbat, PixelHD, Anidub, Anidex,
        // public sites written for this app (RS-151, RS-153, RS-154)
        DivxTotal, EpubLibre, DonTorrent, TamilMv, Anilibria,
        // through the access the sites offer to programs (RS-211, RS-213)
        Torlock, Bt4g,
    ) + SearchPage.ALL // opened by the user, never asked by the app (RS-218, RS-219)
    private val byId = ALL.associateBy { it.id }
    fun get(id: String): NativeTracker? = byId[id]

    private val byHandHosts = ALL.filter { it.byHand }.flatMap { it.links }.map { NativeTracker.host(it) }.toSet()

    /** RS-166: [url] is a page of a site whose downloads only the user can do, in the browser. */
    fun byHand(url: String): Boolean = NativeTracker.host(url) in byHandHosts

    private val pageHosts = SearchPage.ALL.flatMap { it.links }.map { NativeTracker.host(it).removePrefix("www.") }.toSet()

    /** RS-218: [url] is on a site the app never reads: nothing to keep of a visit, nothing to search again. */
    fun pageOnly(url: String): Boolean = NativeTracker.host(url).removePrefix("www.") in pageHosts
}
