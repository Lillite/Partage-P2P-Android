package fr.lillite.partage.core.automation

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** The connection the phone is on, as the automation sees it (CF-66). */
data class NetContext(
    val kind: Kind,
    /** Wi-Fi name, when Android gives it (location permission). */
    val ssid: String? = null,
    val vpn: Boolean = false,
) {
    enum class Kind { WIFI, MOBILE, ETHERNET, NONE }
}

/**
 * A profile: a named set of settings written over the current ones when it applies (CF-66,
 * CF-86). [settings] is a part of the settings document (only the leaves it holds change).
 */
@Serializable
data class SettingsProfile(val id: String, val name: String, val settings: String = "{}")

/** When a network profile applies (CF-66). */
@Serializable
data class NetworkRule(
    /** « wifi:<ssid> » a known Wi-Fi, « wifi-public » any other Wi-Fi, « mobile » mobile data, « ethernet ». */
    val match: String,
    /** The profile applied (id), or empty for none. */
    val profile: String = "",
    /** Public Wi-Fi: nothing runs without a VPN. */
    val requireVpn: Boolean = false,
)

object NetworkProfiles {
    data class Decision(val rule: NetworkRule?, val profile: String?, val holdForVpn: Boolean)

    /** The rule for [ctx]: the known Wi-Fi first, then « public » Wi-Fi, mobile, ethernet. */
    fun choose(rules: List<NetworkRule>, ctx: NetContext): Decision {
        val rule = when (ctx.kind) {
            NetContext.Kind.WIFI -> {
                val ssid = ctx.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
                // A Wi-Fi whose name Android hides (no location permission, app in the background) is
                // not taken for a public one: the home Wi-Fi would then be held for a VPN.
                if (ssid == null) null
                else rules.firstOrNull { it.match == "wifi:$ssid" } ?: rules.firstOrNull { it.match == "wifi-public" }
            }

            NetContext.Kind.MOBILE -> rules.firstOrNull { it.match == "mobile" }

            NetContext.Kind.ETHERNET -> rules.firstOrNull { it.match == "ethernet" }

            NetContext.Kind.NONE -> null
        }
        return Decision(rule, rule?.profile?.takeIf { it.isNotBlank() }, rule?.requireVpn == true && !ctx.vpn)
    }
}

/**
 * « Si… alors… » rules for the whole app (CF-86). One event, one condition, one action; the
 * engine is pure: the app feeds it the events and carries out the actions.
 */
@Serializable
data class AutoRule(
    val id: String,
    val name: String = "",
    val enabled: Boolean = true,
    /** CHARGER_ON, CHARGER_OFF, BATTERY_BELOW, BATTERY_ABOVE, DOWNLOAD_DONE, ALL_DONE, NETWORK_WIFI, NETWORK_MOBILE, VPN_DOWN, TIME. */
    val trigger: String,
    /** Threshold (battery %), minute of the day (TIME), or 0. */
    val value: Int = 0,
    /** Text filter for DOWNLOAD_DONE (name contains, empty = any). */
    val filter: String = "",
    /** SPEED_MAX, SPEED_TURTLE, PAUSE_ALL, RESUME_ALL, PROFILE, MOVE_AND_SHARE, NOTIFY, STOP_APP. */
    val action: String,
    /** Profile id (PROFILE) or folder (MOVE_AND_SHARE, a SAF tree address). */
    val target: String = "",
)

sealed interface AutoEvent {
    data class Charger(val on: Boolean) : AutoEvent
    data class Battery(val percent: Int, val before: Int) : AutoEvent
    data class DownloadDone(val name: String, val path: String) : AutoEvent
    data object AllDone : AutoEvent
    data class Network(val ctx: NetContext) : AutoEvent
    data object VpnDown : AutoEvent

    /** A minute of the day went by (0..1439). */
    data class Minute(val minuteOfDay: Int) : AutoEvent
}

object AutoRules {
    val TRIGGERS = linkedMapOf(
        "CHARGER_ON" to "Le chargeur est branché",
        "CHARGER_OFF" to "Le chargeur est débranché",
        "BATTERY_BELOW" to "La batterie passe sous un seuil",
        "BATTERY_ABOVE" to "La batterie passe au-dessus d'un seuil",
        "DOWNLOAD_DONE" to "Un téléchargement se termine",
        "ALL_DONE" to "Tous les téléchargements sont finis",
        "NETWORK_WIFI" to "Le téléphone passe en Wi-Fi",
        "NETWORK_MOBILE" to "Le téléphone passe en données mobiles",
        "VPN_DOWN" to "Le VPN se coupe",
        "TIME" to "À une heure donnée",
    )
    val ACTIONS = linkedMapOf(
        "SPEED_MAX" to "Vitesse maximale",
        "SPEED_TURTLE" to "Vitesse réduite (mode tortue)",
        "PAUSE_ALL" to "Tout mettre en pause",
        "RESUME_ALL" to "Tout reprendre",
        "PROFILE" to "Appliquer un profil",
        "MOVE_AND_SHARE" to "Déplacer le fichier et le partager",
        "NOTIFY" to "Me prévenir",
        "STOP_APP" to "Arrêter l'appli",
    )

    /** The rules that fire for [e]. A battery threshold fires when it is crossed, not at each reading. */
    fun fire(rules: List<AutoRule>, e: AutoEvent): List<AutoRule> = rules.filter { r -> r.enabled && matches(r, e) }

    fun matches(r: AutoRule, e: AutoEvent): Boolean = when (r.trigger) {
        "CHARGER_ON" -> e is AutoEvent.Charger && e.on
        "CHARGER_OFF" -> e is AutoEvent.Charger && !e.on
        "BATTERY_BELOW" -> e is AutoEvent.Battery && e.before >= r.value && e.percent < r.value
        "BATTERY_ABOVE" -> e is AutoEvent.Battery && e.before <= r.value && e.percent > r.value
        "DOWNLOAD_DONE" -> e is AutoEvent.DownloadDone && (r.filter.isBlank() || e.name.contains(r.filter, ignoreCase = true))
        "ALL_DONE" -> e is AutoEvent.AllDone
        "NETWORK_WIFI" -> e is AutoEvent.Network && e.ctx.kind == NetContext.Kind.WIFI
        "NETWORK_MOBILE" -> e is AutoEvent.Network && e.ctx.kind == NetContext.Kind.MOBILE
        "VPN_DOWN" -> e is AutoEvent.VpnDown
        "TIME" -> e is AutoEvent.Minute && e.minuteOfDay == r.value
        else -> false
    }

    /** A sentence for the list of rules. */
    fun describe(r: AutoRule, profileName: (String) -> String = { it }): String {
        val t = when (r.trigger) {
            "BATTERY_BELOW" -> "la batterie passe sous ${r.value} %"
            "BATTERY_ABOVE" -> "la batterie passe au-dessus de ${r.value} %"
            "DOWNLOAD_DONE" -> "un téléchargement se termine" + if (r.filter.isNotBlank()) " (nom contenant « ${r.filter} »)" else ""
            "TIME" -> "il est %02d:%02d".format(r.value / 60, r.value % 60)
            else -> TRIGGERS[r.trigger]?.replaceFirstChar { it.lowercase() } ?: r.trigger
        }
        val a = when (r.action) {
            "PROFILE" -> "appliquer le profil « ${profileName(r.target)} »"
            else -> ACTIONS[r.action]?.replaceFirstChar { it.lowercase() } ?: r.action
        }
        return "Si $t, alors $a."
    }
}

/**
 * Stop the app when everything is done (CF-88), on both networks: no download left (finished
 * or paused by the user does not count as « left »), or every finished one above a ratio.
 */
object StopWhenDone {
    data class Item(val finished: Boolean, val pausedByUser: Boolean, val ratio: Double?)

    /** [mode]: 0 off, 1 when every download is finished, 2 when finished and every ratio ≥ [ratio]. */
    fun shouldStop(mode: Int, items: List<Item>, ratio: Double): Boolean {
        if (mode == 0 || items.isEmpty()) return false
        val active = items.filterNot { it.pausedByUser }
        if (active.isEmpty() || active.any { !it.finished }) return false
        if (mode == 2) return active.all { (it.ratio ?: 0.0) >= ratio }
        return true
    }
}

/** Helpers to read a profile's settings. */
object Profiles {
    fun parse(json: String): JsonObject = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: JsonObject(emptyMap())
}
