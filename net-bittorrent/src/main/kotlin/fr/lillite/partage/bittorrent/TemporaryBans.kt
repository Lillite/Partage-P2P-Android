package fr.lillite.partage.bittorrent

import java.util.concurrent.ConcurrentHashMap

/** LD-45: a peer kept out for a while by one of our rules, for the list the user sees. */
data class TemporaryBan(val address: String, val reason: String, val until: Long)

/** The peers our rules keep out for a while (LD-26, LD-27 and the excessive download rule); nothing is saved. */
internal class TemporaryBans(private val now: () -> Long = System::currentTimeMillis) {
    private val bans = ConcurrentHashMap<String, TemporaryBan>()

    val addresses: Set<String> get() = bans.keys

    /** True when [address] was not banned yet; a ban already there starts over. */
    fun add(address: String, reason: String): Boolean = bans.put(address, TemporaryBan(address, reason, now() + DURATION_MS)) == null

    fun lift(address: String): Boolean = bans.remove(address) != null

    /** Forgets the bans that ended; true when there were some. */
    fun dropEnded(): Boolean = now().let { t -> bans.entries.removeIf { it.value.until < t } }

    /** The bans in force, the last to end first. */
    fun list(): List<TemporaryBan> = now().let { t -> bans.values.filter { it.until >= t }.sortedByDescending { it.until } }

    companion object {
        const val DURATION_MS = 3 * 3_600_000L
    }
}
