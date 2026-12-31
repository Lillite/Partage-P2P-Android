package fr.lillite.partage.core.trackers

/**
 * Every public list of trackers known on 9 Dec. 2026 (cahier des charges « trackers publics »,
 * https://claude.ai/artifact/DPbobt2AVZ3YgWq6XPDAgW). Each address was opened that day; mirrors
 * are tried in order, the first that answers wins.
 */
object TrackerSources {
    enum class Kind {
        /** The author checks the trackers: an entry may be used before our own test. */
        VERIFIED,
        /** Unchecked or old aggregate: entries are candidates, used only once our test passed. */
        RAW,
        /** Entries to keep out, each with its reason. */
        BLACKLIST,
    }

    enum class Format {
        /** One address per line, blank lines and « # » comments allowed (also accepts commas). */
        LINES,
        /** ngosang / XIU2 style blacklist: « address # reason » or « # Reason » section headers. */
        BLACKLIST,
        /** An HTML page: addresses are picked out of the text. */
        HTML,
    }

    data class Source(
        val id: String,
        val name: String,
        val kind: Kind,
        val format: Format,
        /** The same file at several addresses, best first. */
        val mirrors: List<String>,
        /** Only our GitHub robot reads it (the site's robots.txt forbids bots, or it is an HTML page). */
        val robotOnly: Boolean = false,
        /** Page to show the user for this list. */
        val home: String,
        /**
         * The list no longer answers and no new address was found (ticket 82): it is kept, read every
         * day all the same, and its trackers stay in the catalogue. Says since when and why. Its
         * failure is then written in the report, not raised as a problem; if it answers again, the
         * robot raises it so that this note is taken off.
         */
        val closed: String? = null,
    )

    private fun ngosang(name: String) = listOf(
        "https://raw.githubusercontent.com/ngosang/trackerslist/master/$name.txt",
        "https://ngosang.github.io/trackerslist/$name.txt",
        "https://cdn.jsdelivr.net/gh/ngosang/trackerslist@master/$name.txt",
    )

    private fun xiu2(name: String) = listOf(
        "https://raw.githubusercontent.com/XIU2/TrackersListCollection/master/$name.txt",
        "https://cf.trackerslist.com/$name.txt",
        "https://cdn.jsdelivr.net/gh/XIU2/TrackersListCollection/$name.txt",
        "https://fastly.jsdelivr.net/gh/XIU2/TrackersListCollection/$name.txt",
        "https://gcore.jsdelivr.net/gh/XIU2/TrackersListCollection/$name.txt",
        "https://cdn.statically.io/gh/XIU2/TrackersListCollection/master/$name.txt",
        "https://bitbucket.org/xiu2/trackerslistcollection/raw/master/$name.txt",
    )

    private fun adysec(name: String) = listOf(
        "https://raw.githubusercontent.com/adysec/tracker/main/$name.txt",
        "https://tracker.adysec.com/$name.txt",
    )

    private fun desire(name: String) = listOf(
        "https://raw.githubusercontent.com/DeSireFire/animeTrackerList/master/$name.txt",
        "https://cdn.jsdelivr.net/gh/DeSireFire/animeTrackerList/$name.txt",
    )

    private const val NGOSANG = "https://github.com/ngosang/trackerslist"
    private const val NEWTRACKON = "https://newtrackon.com/list"
    private const val XIU2 = "https://github.com/XIU2/TrackersListCollection"
    private const val ADYSEC = "https://github.com/adysec/tracker"
    private const val HEZHIJIE = "https://github.com/hezhijie0327/Trackerslist"
    private const val DESIRE = "https://github.com/DeSireFire/animeTrackerList"
    private const val LIGHTING = "https://github.com/lighting9999/tracker-project"

    val all: List<Source> = listOf(
        // ngosang: daily, checked by a bot. Every file, including the IP-address spellings.
        Source("ngosang-best", "ngosang · best", Kind.VERIFIED, Format.LINES, ngosang("trackers_best"), home = NGOSANG),
        Source("ngosang-all", "ngosang · all", Kind.VERIFIED, Format.LINES, ngosang("trackers_all"), home = NGOSANG),
        Source("ngosang-udp", "ngosang · UDP", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_udp"), home = NGOSANG),
        Source("ngosang-http", "ngosang · HTTP", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_http"), home = NGOSANG),
        Source("ngosang-https", "ngosang · HTTPS", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_https"), home = NGOSANG),
        Source("ngosang-ws", "ngosang · WebTorrent", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_ws"), home = NGOSANG),
        Source("ngosang-i2p", "ngosang · I2P", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_i2p"), home = NGOSANG),
        Source("ngosang-ygg", "ngosang · Yggdrasil", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_yggdrasil"), home = NGOSANG),
        Source("ngosang-best-ip", "ngosang · best (IP)", Kind.VERIFIED, Format.LINES, ngosang("trackers_best_ip"), home = NGOSANG),
        Source("ngosang-all-ip", "ngosang · all (IP)", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_ip"), home = NGOSANG),
        Source("ngosang-ygg-ip", "ngosang · Yggdrasil (IP)", Kind.VERIFIED, Format.LINES, ngosang("trackers_all_yggdrasil_ip"), home = NGOSANG),
        Source("ngosang-blacklist", "ngosang · liste noire", Kind.BLACKLIST, Format.BLACKLIST, ngosang("blacklist"), home = NGOSANG),
        // newTrackon: continuous checks, uptime over the last 1 000 attempts. IPv4-only and
        // IPv6-only trackers are both included (the app picks by the network it has).
        Source(
            "newtrackon-stable", "newTrackon · stable", Kind.VERIFIED, Format.LINES,
            listOf("https://newtrackon.com/api/stable?include_ipv4_only_trackers=1&include_ipv6_only_trackers=1"), home = NEWTRACKON,
        ),
        Source(
            "newtrackon-live", "newTrackon · répondent maintenant", Kind.VERIFIED, Format.LINES,
            listOf("https://newtrackon.com/api/live"), home = NEWTRACKON,
        ),
        Source("newtrackon-all", "newTrackon · tous", Kind.RAW, Format.LINES, listOf("https://newtrackon.com/api/all"), robotOnly = true, home = NEWTRACKON),
        // XIU2: daily aggregate of ngosang, newTrackon, itzmx, tinytorrent, torrenttrackerlist.com, DeSireFire.
        Source("xiu2-best", "XIU2 · best", Kind.VERIFIED, Format.LINES, xiu2("best"), home = XIU2),
        Source("xiu2-all", "XIU2 · all", Kind.VERIFIED, Format.LINES, xiu2("all"), home = XIU2),
        Source("xiu2-http", "XIU2 · HTTP", Kind.VERIFIED, Format.LINES, xiu2("http"), home = XIU2),
        Source("xiu2-nohttp", "XIU2 · sans HTTP", Kind.VERIFIED, Format.LINES, xiu2("nohttp"), home = XIU2),
        Source("xiu2-other", "XIU2 · autres", Kind.RAW, Format.LINES, xiu2("other"), home = XIU2),
        Source("xiu2-blacklist", "XIU2 · liste noire", Kind.BLACKLIST, Format.BLACKLIST, xiu2("blacklist"), home = XIU2),
        // adysec: daily, Rust checker; « all » is the unchecked aggregate (about 3 600 addresses).
        Source("adysec-best", "adysec · vérifiés", Kind.VERIFIED, Format.LINES, adysec("trackers_best"), home = ADYSEC),
        Source("adysec-best-wss", "adysec · WebTorrent", Kind.VERIFIED, Format.LINES, adysec("trackers_best_wss"), home = ADYSEC),
        Source("adysec-all", "adysec · tous (non vérifiés)", Kind.RAW, Format.LINES, adysec("trackers_all"), robotOnly = true, home = ADYSEC),
        // hezhijie0327: daily, DNS + TCP port; UDP through nmap (port open, not a real announce).
        Source(
            "hezhijie-tracker", "hezhijie0327 · vérifiés", Kind.VERIFIED, Format.LINES,
            listOf("https://raw.githubusercontent.com/hezhijie0327/Trackerslist/main/dist/tracker.txt"), home = HEZHIJIE,
        ),
        Source(
            "hezhijie-combine", "hezhijie0327 · tous", Kind.RAW, Format.LINES,
            listOf("https://raw.githubusercontent.com/hezhijie0327/Trackerslist/main/dist/combine.txt"), robotOnly = true, home = HEZHIJIE,
        ),
        // evilbit: 30-day uptime, BEP 34 denials excluded. Its robots.txt forbids bots on /api/list:
        // read by our GitHub robot only, once a day, never by the phones.
        Source(
            "evilbit-stable", "evilbit · stable", Kind.VERIFIED, Format.LINES,
            listOf("https://tracker.evilbit.de/api/list?format=txt&include_ipv4_only_trackers=1&include_ipv6_only_trackers=1"),
            robotOnly = true, home = "https://tracker.evilbit.de/lists",
        ),
        // DeSireFire (anime, last update shown Jan. 2024): candidates only; AT_bad joins the blacklist.
        Source("desire-all", "DeSireFire · tous", Kind.RAW, Format.LINES, desire("AT_all"), robotOnly = true, home = DESIRE),
        Source("desire-ws", "DeSireFire · WebTorrent", Kind.RAW, Format.LINES, desire("AT_all_ws"), home = DESIRE),
        Source("desire-bad", "DeSireFire · mauvais", Kind.BLACKLIST, Format.BLACKLIST, desire("AT_bad"), home = DESIRE),
        // Tunglies: daily, deduplicated, unchecked (adds the trackers of bangumi.moe and acg.rip).
        Source(
            "tunglies-all", "Tunglies · tous", Kind.RAW, Format.LINES,
            listOf("https://raw.githubusercontent.com/Tunglies/TrackersList/main/all.txt"), robotOnly = true,
            home = "https://github.com/Tunglies/TrackersList",
        ),
        // itzmx (a source of XIU2): 35 entries, 4 of them IPv6 literals.
        Source(
            "itzmx", "itzmx", Kind.RAW, Format.LINES,
            listOf("https://raw.githubusercontent.com/1265578519/OpenTracker/master/tracker.txt"),
            home = "https://github.com/1265578519/OpenTracker",
        ),
        // lighting9999 (added 31 Dec. 2026): daily, its own checker (UDP connect, HTTP announce)
        // over about 40 other GitHub lists; 15 of its live trackers were unknown to our catalogue.
        Source(
            "lighting9999-best", "lighting9999 · vérifiés", Kind.RAW, Format.LINES,
            listOf("https://raw.githubusercontent.com/lighting9999/tracker-project/master/public/trackers_best.txt"),
            home = LIGHTING,
        ),
        Source(
            "lighting9999-all", "lighting9999 · tous (non vérifiés)", Kind.RAW, Format.LINES,
            listOf("https://raw.githubusercontent.com/lighting9999/tracker-project/master/public/tracker_all.txt"),
            robotOnly = true, home = LIGHTING,
        ),
        // i2psnark's built-in list (no download: written in [i2psnark]).
        Source("i2psnark", "i2psnark (client I2P officiel)", Kind.RAW, Format.LINES, emptyList(), home = "https://github.com/i2p/i2p.i2p/blob/master/apps/i2psnark/java/src/org/klomp/snark/SnarkManager.java"),
        // HTML pages, read by the robot only; every entry is tested before use.
        Source(
            "torrenttrackerlist", "torrenttrackerlist.com", Kind.RAW, Format.HTML,
            listOf("https://www.torrenttrackerlist.com/torrent-tracker-list"), robotOnly = true,
            home = "https://www.torrenttrackerlist.com/torrent-tracker-list",
        ),
        Source(
            "torrenttracker-stable", "torrenttracker.org · stables", Kind.RAW, Format.HTML,
            listOf("https://www.torrenttracker.org/stable-torrent-trackers"), robotOnly = true,
            home = "https://www.torrenttracker.org/",
        ),
        Source(
            "torrenttracker-recent", "torrenttracker.org · récents", Kind.RAW, Format.HTML,
            listOf("https://www.torrenttracker.org/recent-torrent-trackers"), robotOnly = true,
            home = "https://www.torrenttracker.org/",
        ),
        Source(
            "tinytorrent", "tinytorrent.net", Kind.RAW, Format.HTML,
            listOf("https://tinytorrent.net/best-torrent-tracker-list-updated/"), robotOnly = true,
            home = "https://tinytorrent.net/best-torrent-tracker-list-updated/",
            closed = "HTTP 500 à chaque relevé depuis le 11 déc. 2026, aucune nouvelle adresse trouvée le 26 déc. (ticket 82)",
        ),
    )

    /**
     * i2psnark's open trackers (SnarkManager, read on 9 Dec. 2026). Its own list gives the announce
     * address of DgTrack and InsulaOcculta; the others are opentracker servers whose path is not
     * written there: « /a » is tried, and our robot's test through I2P decides.
     */
    val i2psnark: List<String> = TrackerUrl.I2P_B32.values.map { "http://$it/a" } + listOf(
        "udp://w7tpbzncbcocrqtwwm3nezhnnsw4ozadvi2hmvzdhrqzfxfum7wa.b32.i2p:6969/",
        "udp://2rv2kch37xsn2fqdz6huyevq76njop4inumscnspklh3ufo7mkwa.b32.i2p:6969/",
        "http://tracker2.postman.i2p/announce.php",
    )

    fun byId(id: String): Source? = all.firstOrNull { it.id == id }

    /** Sources a phone may read itself when our robot's catalogue cannot be reached. */
    val forPhones: List<Source> get() = all.filter { !it.robotOnly && it.mirrors.isNotEmpty() }

    /**
     * Our robot's catalogue (branch « donnees-trackers » of the app's repository), read first by
     * the phones: one download replaces every list above and carries our own test results.
     */
    val catalogue: List<String> = listOf(
        "https://raw.githubusercontent.com/Lillite/Partage-P2P-Android/donnees-trackers/catalogue-app.json",
        "https://cdn.jsdelivr.net/gh/Lillite/Partage-P2P-Android@donnees-trackers/catalogue-app.json",
    )
}
