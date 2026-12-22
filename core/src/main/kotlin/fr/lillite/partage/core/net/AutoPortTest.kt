package fr.lillite.partage.core.net

/**
 * CX-59: when « Tester mes ports » runs by itself. Once per network, [afterMs] after the phone
 * arrives on it (the box has had time to answer the openings), and never twice within [gapMs] on
 * the same network: a Wi-Fi that comes and goes is not tested at each return. A network is told
 * apart by its key (interface, DHCP server, domains: never the Wi-Fi name).
 */
class AutoPortTest(
    private val now: () -> Long,
    val afterMs: Long = 120_000,
    val gapMs: Long = 3_600_000,
) {
    private val last = HashMap<String, Long>()

    /**
     * True when the test should run now on [network], and then counts it as run. False when it is
     * turned off ([enabled]), when the network is unknown, or when it ran there less than [gapMs] ago.
     */
    @Synchronized
    fun take(network: String?, enabled: Boolean): Boolean {
        if (!enabled || network.isNullOrEmpty()) return false
        val t = now()
        val prev = last[network]
        if (prev != null && t - prev < gapMs) return false
        last[network] = t
        return true
    }
}
