package fr.lillite.partage.ed2k

/**
 * SV-8: the known less safe eD2k servers, shown to the user (never used on their own), each with
 * its reason and where it comes from. Every address is from the eMule sources report of
 * 9 Dec. 2026 (section « Serveurs à écarter »: aMule wiki and documentation, the four public
 * probes eMule Security, Telemacore, eMule.co.uk and Shortypower). Nothing is made up: no public
 * list of fake servers has been kept up to date since about 2010, and eMule Security's IP filter
 * (whose fake servers are shown too, SV-9) stays the only maintained one.
 */
object RiskyServers {
    /** One catalogue entry: the server, why it is less safe and the written source. */
    data class Entry(val name: String, val host: String, val port: Int, val reason: String, val source: String) {
        val id: String get() = "$host:$port"
        fun toServer() = ServerEntry(name, host, port, description = reason, origin = ServerOrigin.RISKY)
    }

    private const val SEIZED = "serveur saisi le 21 février 2006 par la police fédérale belge : l'original n'existe plus, " +
        "tout serveur qui répondrait à cette adresse ou sous ce nom serait un autre"
    private const val DEAD = "adresse morte (absente des quatre sondes publiques du 9 déc. 2026) encore recopiée par des blogs : " +
        "n'importe qui peut reprendre une adresse abandonnée"
    private const val PROBES = "sondes eMule Security, Telemacore, eMule.co.uk et Shortypower du 9 déc. 2026"

    val ALL: List<Entry> = listOf(
        Entry("Razorback 2", "195.245.244.243", 4661, SEIZED, "wiki aMule"),
        Entry("Razorback 2.1", "195.245.244.244", 3000, SEIZED, "wiki aMule"),
        Entry(
            "eMule Security No4", "77.120.115.66", 5041,
            "même adresse publiée sous deux noms (« eMule Security No4 » et « UsenetNL.biz ») : usurpation du nom eMule Security",
            "liste « de secours » d'un blog, $PROBES",
        ),
        Entry("eMule Security (ancien nom)", "45.82.80.155", 5687, DEAD + " ; eMule Security ne publie plus de serveur à son nom", PROBES),
        Entry("eMule Security (ancien nom)", "95.211.73.65", 6348, DEAD + " ; eMule Security ne publie plus de serveur à son nom", PROBES),
        Entry("eMule Security (ancien nom)", "213.155.20.16", 4242, DEAD + " ; eMule Security ne publie plus de serveur à son nom", PROBES),
        Entry("GrupoTS", "145.239.2.134", 4661, DEAD, PROBES),
        Entry("Astra-1", "92.38.184.138", 51127, "$DEAD ; les serveurs Astra vivants ont d'autres adresses", PROBES),
        Entry("Astra-2", "95.217.134.86", 22888, "$DEAD ; les serveurs Astra vivants ont d'autres adresses", PROBES),
        Entry("Astra-6", "92.38.163.210", 35037, "$DEAD ; les serveurs Astra vivants ont d'autres adresses", PROBES),
        Entry("PeerBooter", "212.83.184.152", 7111, DEAD, PROBES),
        Entry("PEERATES.NET", "62.210.28.77", 7111, DEAD, PROBES),
        Entry("PEERATES.NET", "88.190.202.44", 7111, DEAD, PROBES),
        Entry("TV Underground", "176.103.48.36", 4184, DEAD, PROBES),
        Entry("TV Underground", "193.169.87.52", 4184, DEAD, PROBES),
    )

    private val byId: Map<String, Entry> = ALL.associateBy { it.id }

    /** The catalogue as server entries, merged into the list at every start (origin [ServerOrigin.RISKY]). */
    fun servers(): List<ServerEntry> = ALL.map { it.toServer() }

    fun of(e: ServerEntry): Entry? = byId[e.id]

    fun isListed(id: String): Boolean = id in byId
}
