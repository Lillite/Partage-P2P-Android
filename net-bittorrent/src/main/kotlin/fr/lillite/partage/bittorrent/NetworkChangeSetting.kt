package fr.lillite.partage.bittorrent

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.net.NetworkMove
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.settings_pack
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong

/** CX-65: the engine setting of patch 0026, found by its name: the generated Java bindings do not list it. */
internal object NetworkChangeSetting {
    private const val NAME = "network_change"
    private val serial = AtomicLong()

    /** The number of the setting, -1 with an engine built without the patch. */
    private val number: Int by lazy {
        runCatching {
            val first = settings_pack.string_types.user_agent.swigValue()
            (first until first + settings_pack.num_string_settings).firstOrNull { libtorrent.name_for_setting(it) == NAME } ?: -1
        }.getOrDefault(-1).also { if (it < 0) Journal.w("BitTorrent", "Moteur sans reprise rapide (correctif 0026 absent)") }
    }

    val known: Boolean get() = number >= 0

    fun put(p: SettingsPack, m: NetworkMove.Move, alwaysHere: List<String> = LOOPBACK): SettingsPack =
        if (number < 0) p else p.setString(number, value(m, serial.incrementAndGet(), alwaysHere))

    /** "serial window families [addresses]"; [alwaysHere]: this device's own services (a local proxy) are never gone. */
    fun value(m: NetworkMove.Move, serial: Long, alwaysHere: List<String> = LOOPBACK): String {
        val families = (if (m.v4) "4" else "") + (if (m.v6) "6" else "")
        val live = m.trusted?.map(::text)?.plus(alwaysHere)?.ifEmpty { listOf("0.0.0.0") }?.joinToString(" ", " ").orEmpty()
        return "$serial ${m.windowS} ${families.ifEmpty { "-" }}$live"
    }

    /** Without the « %wlan0 » Java adds to link-local addresses. */
    private fun text(a: InetAddress) = a.hostAddress.orEmpty().substringBefore('%')

    val LOOPBACK = listOf("127.0.0.1", "::1")
}
