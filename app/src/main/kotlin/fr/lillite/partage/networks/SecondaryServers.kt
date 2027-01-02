package fr.lillite.partage.networks

import fr.lillite.partage.EmuleSettings
import fr.lillite.partage.ed2k.ServerPolicy

/** SV-35: the secondary servers on Wi-Fi and on mobile data, in numbers or as [all]. */
internal fun secondaryServers(e: EmuleSettings, all: String): Pair<String, String> =
    ServerPolicy.label(e.secondaryWifi, all) to ServerPolicy.label(e.secondaryMobile, all)
