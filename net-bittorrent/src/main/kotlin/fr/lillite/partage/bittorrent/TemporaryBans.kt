package fr.lillite.partage.bittorrent

import java.util.concurrent.ConcurrentHashMap

/** LD-45: a peer kept out for a while by one of our rules, for the list the user sees. */
data class TemporaryBan(val address: String, val reason: String, val until: Long)

/** The peers our rules keep out for a while (LD-26, LD-27 and the excessive download rule); nothing is saved. */
internal class TemporaryBans(private val now: () -> Long = System::currentTimeMillis) {
    private val bans = ConcurrentHashMap<String, TemporaryBan>()

    /** Addresses the user let back in, until their ban would have ended: the same rule does not ban them again at once. */
    private val lifted = ConcurrentHashMap<String, Long>()

    val addresses: Set<String> get() = bans.keys

    /** True when [address] is banned by this call; a ban already there starts over, one lifted by the user does not come back. */
    fun add(address: String, reason: String): Boolean {
        val t = now()
        if ((lifted[address] ?: 0L) >= t) return false
        return bans.put(address, TemporaryBan(address, reason, t + DURATION_MS)) == null
    }

    fun lift(address: String): Boolean {
        val ban = bans.remove(address) ?: return false
        lifted[address] = ban.until
        return true
    }

    /** Forgets the bans that ended; true when there were some. */
    fun dropEnded(): Boolean {
        val t = now()
        lifted.values.removeIf { it < t }
        return bans.entries.removeIf { it.value.until < t }
    }

    /** The bans in force, the last to end first. */
    fun list(): List<TemporaryBan> = now().let { t -> bans.values.filter { it.until >= t }.sortedByDescending { it.until } }

    companion object {
        const val DURATION_MS = 3 * 3_600_000L
    }
}
