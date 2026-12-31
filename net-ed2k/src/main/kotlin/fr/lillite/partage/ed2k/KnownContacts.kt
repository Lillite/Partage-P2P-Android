package fr.lillite.partage.ed2k

import fr.lillite.partage.core.chat.Outbox
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/** Where our contacts are: tells whether a connection comes from the address we know for a user hash (ED-94). */
class KnownContacts(
    private val friends: () -> List<Friend>,
    private val chats: () -> List<Conversation>,
    private val outbox: () -> List<Outbox.Item>,
    private val members: () -> List<DirectoryEntry>,
    private val hasPrivateFiles: (String) -> Boolean,
) {
    /** Names typed by the user (dynamic DNS), and the address each one last gave. */
    private val resolved = ConcurrentHashMap<String, String>()

    fun remember(host: String, address: InetAddress?) {
        val ip = address?.hostAddress ?: return
        if (host == ip) return
        if (resolved.size > 500) resolved.clear()
        resolved[host] = ip
    }

    /** True: [ip] is where we know [user]. False: we know [user], elsewhere. Null: nothing ties us to [user]. */
    fun at(user: String, ip: String?): Boolean? {
        // the directory too: a contact found there may have moved before we ever met it
        val hosts = friends().filter { it.userHash == user }.map { it.host } + answered(user).map { it.host } +
            outbox().filter { it.contact == user }.map { it.host } + members().filter { it.userHash == user }.map { it.host }
        if (hosts.any { same(it, ip) }) return true
        if (hosts.isEmpty() && byAddress().any { same(it, ip) }) return true
        return if (hosts.isEmpty() && !hasPrivateFiles(user)) null else false
    }

    private fun answered(user: String) = chats().filter { c -> c.key == user && c.messages.any { !it.incoming } }

    /** Those who already count as contacts: friends, people the user answered. */
    fun users(): Set<String> =
        (friends().mapNotNull { it.userHash } + chats().filter { c -> !c.room && ':' !in c.key && c.messages.any { !it.incoming } }.map { it.key }).toSet()

    /** Contacts known by their address alone, their user hash not learnt yet. */
    private fun byAddress(): List<String> =
        friends().filter { it.userHash == null }.map { it.host } +
            chats().filter { c -> !c.room && ':' in c.key && c.messages.any { !it.incoming } }.map { it.host }

    fun same(host: String, ip: String?): Boolean = ip != null && host.isNotEmpty() && (host == ip || resolved[host] == ip)
}
