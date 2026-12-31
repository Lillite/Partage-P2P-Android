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

    enum class Place {
        /** Where the user chose or answered that contact. */
        CHOSEN,

        /** Where the directory says a contact never met is now: anybody can publish there, it confirms no key. */
        DIRECTORY,
        ELSEWHERE,
    }

    /** Is [ip] where we know [user]? Null: nothing ties us to that user. */
    fun at(user: String, ip: String?): Place? {
        val friends = friends().filter { it.userHash == user }
        val chats = answered(user)
        val chosen = friends.map { it.host } + chats.map { it.host }
        if ((if (chosen.isEmpty()) byAddress() else chosen).any { same(it, ip) }) return Place.CHOSEN
        val waiting = outbox().filter { it.contact == user }.map { it.host }
        if (chosen.isEmpty() && waiting.isEmpty() && !hasPrivateFiles(user)) return null
        val met = friends.any { it.lastSeen > 0 } || chats.any { c -> c.messages.any { it.incoming } }
        val now = if (met) emptyList() else waiting + members().filter { it.userHash == user }.map { it.host }
        return if (now.any { same(it, ip) }) Place.DIRECTORY else Place.ELSEWHERE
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
