package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.SecondPath
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack

/** VT-T15: the engine setting of patch 0025, found by its name: the generated Java bindings do not list it. */
internal object SecondPathSetting {
    private const val NAME = "second_path"

    /** The number of the setting, -1 with an engine built without the patch. */
    private val number: Int by lazy {
        runCatching {
            val first = settings_pack.string_types.user_agent.swigValue()
            (first until first + settings_pack.num_string_settings).firstOrNull { libtorrent.name_for_setting(it) == NAME } ?: -1
        }.getOrDefault(-1).also { if (it < 0) Journal.w("BitTorrent", "Moteur sans second réseau (correctif 0025 absent)") }
    }

    val known: Boolean get() = number >= 0

    fun put(p: SettingsPack, path: SecondPath?): SettingsPack = if (number < 0) p else p.setString(number, path?.setting.orEmpty())
}

/** VT-T15: what the second network carried (M10): bytes with their TCP/IP headers, connections open, tried, made, refused by Android. */
data class SecondPathCounts(
    val received: Long = 0,
    val sent: Long = 0,
    val peers: Int = 0,
    val attempts: Long = 0,
    val connected: Long = 0,
    val refused: Long = 0,
    /** Every byte the session received, both networks together, headers included. */
    val totalReceived: Long = 0,
    /** Every connected peer, both networks together. */
    val totalPeers: Int = 0,
) {
    val used: Long get() = received + sent

    companion object {
        fun of(counters: Map<String, Long>): SecondPathCounts {
            fun n(name: String) = counters[name] ?: 0L
            return SecondPathCounts(
                n("peer.second_path_recv_bytes"), n("peer.second_path_sent_bytes"), n("peer.num_second_path_connected").toInt(),
                n("peer.second_path_attempts"), n("peer.second_path_connected"), n("peer.second_path_refused"),
                n("net.recv_bytes") + n("net.recv_ip_overhead_bytes"), n("peer.num_peers_connected").toInt(),
            )
        }
    }
}
