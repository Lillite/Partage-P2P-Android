package fr.lillite.partage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * ED-78: eMule settings profiles. A profile sets the values that decide speed, load and
 * discretion; the user's own choices elsewhere (folders, lists, friends, VPN…) are kept.
 */
enum class EmuleProfile(val label: String, val help: String) {
    SIMPLE(
        "Simple",
        "Réglages sages et peu de connexions : pour un usage léger, la batterie et un vieux routeur",
    ),
    BALANCED(
        "Équilibré",
        "Les valeurs d'eMule : bon débit sans pousser le téléphone ni la box",
    ),
    MAX_SPEED(
        "Vitesse maximale",
        "Tout à fond pour un téléphone récent : 2000 connexions, sources illimitées, 3 serveurs secondaires en Wi-Fi comme en mobile",
    ),
    DISCREET(
        "Discret",
        "Chiffrement exigé, aucune liste de fichiers montrée, pas de buddy ni de serveurs secondaires, messages des amis seulement",
    );

    /** Lot L3: [label] in the app's language (the French stays for the journal and the tests). */
    val shownLabel: String get() = EmuleCatalogTexts.of("profile.$name.label") ?: label

    /** Lot L3: [help] in the app's language. */
    val shownHelp: String get() = EmuleCatalogTexts.of("profile.$name.help") ?: help

    /**
     * [e] with this profile's values. No profile limits sources: profiles change the load
     * (connections, servers), never what can be found (maintainer's rule, 9 Dec. 2026).
     */
    fun applyTo(e: EmuleSettings): EmuleSettings {
        val base = e.copy(profile = name)
        return when (this) {
            SIMPLE -> base.copy(
                maxConnections = 200, newConnectionsPer5s = 25, halfOpen = 20,
                secondaryWifi = 1, secondaryMobile = 0,
                maxSourcesPerFile = 0, maxSourcesTotal = 0,
                kadParallel = 3, maxQueue = 2_000, uploadSlots = 0,
                obfuscation = 2, showShared = 1, kadServeBuddy = true,
                diskBufferMb = 16, linkIpv6 = true, linkNatTraversal = true,
            )
            BALANCED -> base.copy(
                maxConnections = 300, newConnectionsPer5s = 35, halfOpen = 30,
                secondaryWifi = 2, secondaryMobile = 0,
                maxSourcesPerFile = 0, maxSourcesTotal = 0,
                kadParallel = 4, maxQueue = 5_000, uploadSlots = 0,
                obfuscation = 2, showShared = 1, kadServeBuddy = true,
                diskBufferMb = 24, linkIpv6 = true, linkNatTraversal = true,
            )
            MAX_SPEED -> base.copy(
                maxConnections = 2_000, newConnectionsPer5s = 100, halfOpen = 100,
                secondaryWifi = 3, secondaryMobile = 3,
                maxSourcesPerFile = 0, maxSourcesTotal = 0,
                kadParallel = 5, maxQueue = 5_000, uploadSlots = 0,
                obfuscation = 2, showShared = 1, kadServeBuddy = true,
                diskBufferMb = 32, linkIpv6 = true, linkNatTraversal = true,
            )
            DISCREET -> base.copy(
                maxConnections = 250, newConnectionsPer5s = 25, halfOpen = 25,
                secondaryWifi = 0, secondaryMobile = 0,
                maxSourcesPerFile = 0, maxSourcesTotal = 0,
                kadParallel = 3, maxQueue = 2_000,
                obfuscation = 3, showShared = 0, messagesFriendsOnly = true, spamFilter = true,
                kadServeBuddy = false, showServerMessages = false, addAnnouncedServers = false, addClientServers = false,
                ipFilter = true, antiLeech = true,
                // reaching other apps directly shows our IPv6 address and opens a UDP port
                linkIpv6 = false, linkNatTraversal = false,
                diskBufferMb = 24,
            )
        }
    }

    companion object {
        fun of(name: String): EmuleProfile = entries.firstOrNull { it.name == name } ?: MAX_SPEED

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

        /** What is never exported: tied to this phone (folders, ports, dates, counters). */
        private val LOCAL = setOf(
            "shareFolders", "shareHeld", "shareWhole", "finishedFolder", "tcpPort", "udpPort", "lastListUpdate", "ipFilterLastUpdate",
            "vpnInterface", "powerShare", "proxyPassword",
        )

        /** The eMule settings as JSON, without what belongs to this phone only. */
        fun export(e: EmuleSettings): String {
            val o = json.encodeToJsonElement(EmuleSettings.serializer(), e).jsonObject
            return json.encodeToString(JsonObject.serializer(), JsonObject(o.filterKeys { it !in LOCAL } + ("format" to kotlinx.serialization.json.JsonPrimitive("partage-p2p-emule-1"))))
        }

        /** [text] read over [current]: unknown keys are ignored, local ones are kept. */
        fun import(text: String, current: EmuleSettings): EmuleSettings {
            val o = json.parseToJsonElement(text).jsonObject
            require(o["format"]?.toString()?.contains("partage-p2p-emule") == true || o.containsKey("maxSourcesPerFile")) { "Ce fichier n'est pas un export de réglages eMule de Partage P2P" }
            val cur = json.encodeToJsonElement(EmuleSettings.serializer(), current).jsonObject
            val merged = JsonObject(cur + o.filterKeys { it in cur && it !in LOCAL })
            return json.decodeFromJsonElement(EmuleSettings.serializer(), merged)
        }
    }
}
