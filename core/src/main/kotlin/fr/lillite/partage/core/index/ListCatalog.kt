package fr.lillite.partage.core.index

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * RS-100, RS-108: the lists of torrents the app offers in one button, kept in the repository
 * (« listes-publiques.json » beside this class) and checked each week by a robot. [Entry.section]
 * « public » holds harvests of the DHT and legal catalogues; « closed » the backups of closed
 * sites, unofficial copies, shown apart (the maintainer's choice of 30 Dec. 2026).
 */
@Serializable
data class ListCatalog(val version: Int = 1, val about: String = "", val lists: List<Entry> = emptyList()) {
    @Serializable
    data class Entry(
        val id: String,
        val name: String,
        val section: String,
        /** « http »: read as it arrives; « magnet » or « torrent »: downloaded by BitTorrent first, then imported. */
        val get: String,
        val url: String,
        val format: String = "",
        /** [format] in English. */
        val formatEn: String? = null,
        val page: String? = null,
        val torrents: Long? = null,
        val bytes: Long? = null,
        val date: String? = null,
        val updated: String? = null,
        /** [updated] in English. */
        val updatedEn: String? = null,
        val about: String = "",
        /** [about] in English. */
        val aboutEn: String? = null,
    ) {
        val closed: Boolean get() = section == CLOSED

        /** Read as it arrives, nothing kept but the index. */
        val direct: Boolean get() = get == HTTP
    }

    val public: List<Entry> get() = lists.filter { !it.closed }
    val closed: List<Entry> get() = lists.filter { it.closed }

    /** What is wrong with the catalogue (none for a good one): read by its test and by the weekly robot. */
    fun problems(): List<String> = buildList {
        if (lists.map { it.id }.toSet().size != lists.size) add("identifiant en double")
        lists.forEach { addAll(problemsOf(it)) }
    }

    private fun problemsOf(e: Entry): List<String> = buildList {
        if (e.section != PUBLIC && e.section != CLOSED) add("${e.id} : section inconnue « ${e.section} »")
        when (e.get) {
            HTTP, TORRENT -> if (!e.url.startsWith("https://")) add("${e.id} : adresse sans https")
            MAGNET -> if (IndexImport.hashOf(MAGNET_HASH.find(e.url)?.groupValues?.get(1).orEmpty()) == null) add("${e.id} : magnet sans empreinte")
            else -> add("${e.id} : façon de télécharger inconnue « ${e.get} »")
        }
        addAll(textProblemsOf(e))
        e.page?.let { if (!it.startsWith("https://")) add("${e.id} : page sans https") }
    }

    /** Each text shown has its English version. */
    private fun textProblemsOf(e: Entry): List<String> = buildList {
        if (e.about.isBlank() || e.aboutEn.isNullOrBlank()) add("${e.id} : description française ou anglaise absente")
        if (e.format.isNotEmpty() && e.formatEn.isNullOrBlank()) add("${e.id} : format sans sa version anglaise")
        if (e.updated != null && e.updatedEn.isNullOrBlank()) add("${e.id} : rythme sans sa version anglaise")
    }

    companion object {
        const val PUBLIC = "public"
        const val CLOSED = "closed"
        const val HTTP = "http"
        const val MAGNET = "magnet"
        const val TORRENT = "torrent"
        const val RESOURCE = "listes-publiques.json"
        private val MAGNET_HASH = Regex("""xt=urn:btih:([0-9A-Za-z]{32,40})""")
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): ListCatalog = json.decodeFromString(serializer(), text)

        /** The catalogue the app was built with. */
        fun bundled(): ListCatalog =
            ListCatalog::class.java.getResourceAsStream(RESOURCE)?.use { parse(it.readBytes().decodeToString()) } ?: ListCatalog()
    }
}
