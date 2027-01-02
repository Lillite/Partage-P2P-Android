package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import org.dkf.jed2k.exception.BaseErrorCode
import org.dkf.jed2k.exception.ErrorCode
import java.util.concurrent.ConcurrentHashMap

/**
 * SV-37: what became of the logins to each server, and when it may be tried again. Used by [Ed2kServers]
 * under its lock, except [networkChanged], [answered] and the readers.
 */
@Suppress("TooManyFunctions") // small events and questions about the same few maps
internal class ServerTrials(
    private val rests: ServerRests,
    private val now: () -> Long,
    /** "ip:port" of a server, the same for its name and its address. */
    private val endpoint: (String) -> String = { it },
) {
    /** "Smart reconnect": a server that just dropped us is not tried again for 2 minutes. */
    private val failedAt = ConcurrentHashMap<String, Long>()

    /** Closes in a row that could not be blamed on the server for sure: each makes the next try wait longer. */
    private val doubtful = ConcurrentHashMap<String, Int>()

    /** Servers that cut a link shortly after the login: not called back at once, even picked by the user. */
    private val cutShort: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val leftAt = ConcurrentHashMap<String, Long>()

    /** When each server last sent something by TCP. */
    private val lastHeard = ConcurrentHashMap<String, Long>()

    /** When a server last answered by UDP. */
    @Volatile var lastAnswer = 0L
        private set

    /** When the phone last changed network: what failed before says nothing any more. */
    @Volatile private var networkAt = 0L

    /** What each server said that explains a refusal, during the link in progress. */
    private val said = HashMap<String, String>()
    private var lastCutAt = Long.MIN_VALUE / 2

    /** Closes that may be refusals, judged a little later: a network going down closes every link too. */
    private class Refusal(val slot: ServerSlot, val kind: RefusalKind, val at: Long, val said: String, val clean: Boolean)

    /** Links reset in a row shortly after the login: one may be the network's fault, several are not. */
    private val resets = ConcurrentHashMap<String, Int>()
    private val refusals = ArrayList<Refusal>()

    fun failed(id: String) { failedAt[id] = now() }
    fun notItsFault(id: String) { failedAt.remove(id) }
    fun left(id: String) { leftAt[id] = now() }
    fun answered() { lastAnswer = now() }

    fun recentlyFailed(id: String): Boolean =
        (failedAt[id] ?: 0) > now() - Ed2kServers.RETRY_DELAY * (1 + (doubtful[id] ?: 0).coerceAtMost(MAX_DOUBT))

    fun justLeft(id: String): Boolean = now() - (leftAt[id] ?: return false) < Ed2kServers.LEFT_GAP

    /** Not at rest, and not one that cut us a moment ago. */
    fun welcome(id: String): Boolean = !(id in cutShort && recentlyFailed(id)) && !atRest(id)

    /** At rest, under this name or the other one of the same server (listed by name and by address). */
    fun atRest(id: String): Boolean = twins(id).any { it.resting(now()) }

    private fun twins(id: String): List<ServerRest> {
        val all = rests.all().ifEmpty { return emptyList() }
        val here = endpoint(id)
        return all.filter { it.id == id || endpoint(it.id) == here }
    }

    /** The name under which the refusals of this server are counted. */
    private fun counted(id: String): String = if (rests[id] != null) id else twins(id).firstOrNull()?.id ?: id

    private fun clearRests(id: String) = (twins(id).map { it.id } + id).forEach(rests::clear)

    /** The user wants [id] tried again. */
    fun forgive(id: String) {
        clearRests(id)
        failedAt.remove(id)
        resets.remove(id)
        leftAt.remove(id)
        doubtful.remove(id)
        cutShort.remove(id)
        refusals.removeAll { it.slot.entry.id == id }
    }

    /** What failed on the old network may have been its fault (a Wi-Fi that blocks eD2k). */
    fun networkChanged() {
        networkAt = now()
        rests.networkChanged()
        doubtful.clear()
        resets.clear()
    }

    /** [id] sent something: the network works, and tries that failed without a culprit no longer wait longer. */
    fun heardFrom(id: String) {
        lastHeard[id] = now()
        doubtful.keys.retainAll(cutShort)
    }

    /** A message of a server: kept when it explains a refusal; told that we are banned, we never come back alone. */
    fun message(slot: ServerSlot, text: String) {
        if (!ServerRests.explains(text)) return
        said[slot.entry.id] = text
        if (!ServerRests.saysBanned(text)) return
        rests.refused(counted(slot.entry.id), RefusalKind.BANNED, now(), text)
        rests.save()
        Journal.w(TAG, "Serveur ${slot.entry.name} : il annonce un bannissement, plus aucun essai automatique : $text")
    }

    /** The server closed the link, or it could not be opened. True when a proof that the network works would help. */
    fun closed(slot: ServerSlot, code: BaseErrorCode): Boolean {
        val id = slot.entry.id
        val t = now()
        leftAt[id] = t
        val why = said.remove(id).orEmpty()
        val short = t - slot.since < Ed2kServers.SHORT_LINK
        if (slot.loggedIn && short) cutShort += id
        if (slot.loggedIn && together(t)) {
            if (short) doubt(id)
            return false
        }
        val clean = code == ErrorCode.END_OF_STREAM
        val kind = when {
            slot.loggedIn -> if (short) RefusalKind.CUT else return false
            clean -> RefusalKind.REFUSED
            else -> RefusalKind.SILENT
        }
        refusals += Refusal(slot, kind, t, why, clean || !slot.loggedIn)
        return true
    }

    /** Several links closed together: the network, not the servers. */
    private fun together(t: Long): Boolean {
        val together = t - lastCutAt < Ed2kServers.CUTS_TOGETHER
        lastCutAt = t
        if (together) {
            val others = refusals.filter { it.kind == RefusalKind.CUT && t - it.at < Ed2kServers.CUTS_TOGETHER }
            refusals.removeAll(others)
            others.forEach { doubt(it.slot.entry.id) }
        }
        return together
    }

    private fun doubt(id: String) { doubtful.merge(id, 1, Int::plus) }

    /**
     * A refusal is held against the server for good only when the network is proven to work after it:
     * another server was heard since, by TCP or UDP. Otherwise a tunnel or a weak Wi-Fi would put every
     * server at rest. One that took the connection and closed it rests a little anyway.
     */
    fun judge(slots: Map<String, ServerSlot>, online: Boolean) {
        val t = now()
        for (l in slots.values) if (l.loggedIn && t - l.since > Ed2kServers.SHORT_LINK) keptUs(l.entry.id)
        val due = refusals.filter { r -> t - r.at >= Ed2kServers.JUDGE_AFTER || proven(r) }.ifEmpty { return }
        refusals.removeAll(due)
        due.filter { online && it.at >= networkAt && slots[it.slot.entry.id]?.loggedIn != true }.forEach(::sentence)
        rests.save()
    }

    private fun sentence(r: Refusal) {
        val id = r.slot.entry.id
        // a clean end comes from the server; a reset or a timeout may come from the network, unless it happens again
        val sure = proven(r) && (r.clean || resets.merge(id, 1, Int::plus)!! >= RESETS_SURE)
        if (!sure) doubt(id)
        if (!sure && r.kind == RefusalKind.SILENT) return
        val rest = rests.refused(counted(id), r.kind, r.at, r.said, sure && r.kind != RefusalKind.SILENT)
        Journal.i(
            TAG,
            "Serveur ${r.slot.entry.name} laissé au repos (${rest.refusals} refus de suite, ${r.kind.name})" +
                if (rest.stopped) " : plus d'essai automatique" else "",
        )
    }

    private fun proven(r: Refusal): Boolean = lastAnswer > r.at || lastHeard.any { (id, at) -> id != r.slot.entry.id && at > r.at }

    /** Kept logged in long enough: whatever it refused before is over, except a ban it announced. */
    private fun keptUs(id: String) {
        if (twins(id).none { it.kind == RefusalKind.BANNED }) clearRests(id)
        resets.remove(id)
        doubtful.remove(id)
        cutShort.remove(id)
        said.remove(id)
    }

    private companion object {
        const val TAG = "eMule serveur"

        /** Resets in a row held against the server. */
        const val RESETS_SURE = 3

        /** Doubtful closes counted at most: 2 minutes for each, 10 in all. */
        const val MAX_DOUBT = 4
    }
}
