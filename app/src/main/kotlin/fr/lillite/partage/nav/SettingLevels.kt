package fr.lillite.partage.nav

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.EmuleSettingsCatalog
import fr.lillite.partage.bittorrent.BtSettings
import fr.lillite.partage.bittorrent.SettingItem

/**
 * Cahier OA, lot 5 (OA-40 to OA-43): the level of each setting, Essentiel or Avancé.
 *
 * - BitTorrent: the keys of [BT_ESSENTIAL] in the catalogue (BtSettingsCatalog) are essential, every
 *   other key is advanced. In « Essentiels » mode a section shows its essential settings and the
 *   advanced ones changed from the profile's value, then « Afficher les N réglages avancés ».
 * - eMule: its simple mode (a switch of its own since the eMule specification) is the essential
 *   level: the keys of [EMULE_ESSENTIAL]. The advanced technical settings that differ from the
 *   recommended value are listed under it, each with « Revenir au défaut ».
 * - The app's own pages (Application, Apparence) hold about twenty settings: all essential.
 *
 * The search finds every setting whatever its level and opens it unfolded (OA-43). Plain Kotlin,
 * tested on the JVM.
 */
object SettingLevels {
    enum class Level { ESSENTIAL, ADVANCED }

    /** OA-40: the essential BitTorrent settings, by catalogue key (about twenty, every section has some). */
    val BT_ESSENTIAL: Set<String> = linkedSetOf(
        // Connexion
        "listenPort", "upnp", "natpmp", "ipVersion", "networkInterface", "connectionsLimit", "connectionsPerTorrent",
        // Découverte de pairs (RS-22: dhtMaxTorrents, dhtMaxPeers and dhtMaxDhtItems stay advanced)
        "dht", "pex", "lsd", "addFallbackTrackers", "dhtIndexer", "tribler",
        // LH-14, LH-16: anonymous by default, and whether we carry others (essential: a choice of privacy)
        "triblerAnonymousByDefault", "triblerRelay", "triblerExit",
        // Débits
        "downloadLimit", "uploadLimit", "altSpeed", "schedule",
        // Téléchargement et file d'attente
        "queueing", "activeDownloads", "activeSeeds", "activeLimit", "firstLastPiecesFirst",
        // Disque et mémoire
        "preallocate", "checkFreeSpace", "minFreeSpaceMiB",
        // Partage
        "shareRatioPercent", "seedTimeLimitMinutes",
        // Sécurité et confidentialité
        "encryption", "anonymousMode", "proxyType", "ipFilterEnabled", "i2pBuiltIn",
    )

    /** OA-40: the eMule settings of its simple mode (the essential level), by catalogue key. */
    val EMULE_ESSENTIAL: Set<String> = linkedSetOf(
        "profile", "profileAuto", "expert",
        "onMobile", "networkMode", "tcpPort", "udpPort", "portMapping", "obfuscation",
        "servers", "updateListOnStart",
        "downloadLimitWifi", "uploadLimitWifi", "uploadLimitMobile",
        "maxSourcesPerFile", "firstLastFirst", "shareFolders", "finishedFolder",
        "ipFilter",
    )

    fun bt(item: SettingItem): Level = if (item.key in BT_ESSENTIAL) Level.ESSENTIAL else Level.ADVANCED

    fun emule(key: String): Level = if (key in EMULE_ESSENTIAL) Level.ESSENTIAL else Level.ADVANCED

    /** What a section of BitTorrent settings shows: its lines, and how many advanced ones stay folded. */
    data class Shown(val items: List<SettingItem>, val folded: Int)

    /**
     * OA-42: the lines of a section. Everything when [all] (« Tous ») or [unfolded]; otherwise the
     * essential lines and the advanced ones that differ from [base] (the profile's value), in the
     * catalogue order.
     */
    fun section(list: List<SettingItem>, bt: BtSettings, base: BtSettings, all: Boolean, unfolded: Boolean): Shown {
        if (all || unfolded) return Shown(list, 0)
        val shown = list.filter { bt(it) == Level.ESSENTIAL || !it.isDefault(bt, base) }
        return Shown(shown, list.size - shown.size)
    }

    /** True when an advanced line is shown only because it was changed (the « modifié » mark). */
    fun changedAdvanced(item: SettingItem, bt: BtSettings, base: BtSettings): Boolean =
        bt(item) == Level.ADVANCED && !item.isDefault(bt, base)

    /**
     * OA-42: the advanced eMule settings shown under the simple mode: those of the technical kind
     * that differ from [recommended], in the catalogue order.
     */
    fun emuleChanged(e: EmuleSettings, recommended: EmuleSettings): List<EmuleSettingsCatalog.Entry> {
        val differing = EmuleSettingsCatalog.differing(e, recommended)
        return EmuleSettingsCatalog.entries.filter { it.key in differing && emule(it.key) == Level.ADVANCED }
    }

    /**
     * How many lines the simple mode leaves to the expert mode: the lines (by their title, several
     * settings can share one) of the settings shown, not internal, that the simple page does not hold.
     */
    fun emuleFolded(): Int {
        val shown = EmuleSettingsCatalog.entries.filter { it.kind != EmuleSettingsCatalog.Kind.INTERNAL }
        val simple = shown.filter { emule(it.key) == Level.ESSENTIAL }.map { it.screen }.toSet()
        return shown.filter { emule(it.key) == Level.ADVANCED }.map { it.screen }.filter { it !in simple }.toSet().size
    }
}
