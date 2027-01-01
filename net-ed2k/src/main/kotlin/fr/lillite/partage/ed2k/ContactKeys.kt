package fr.lillite.partage.ed2k

import fr.lillite.partage.core.Journal
import fr.lillite.partage.core.files.writeTextAtomically
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The key of each contact (ED-94). The credits keep the first key anybody gives for a user hash, as eMule
 * does: good enough for a place in a queue. A contact's own key is one it proved from the address we know
 * for it, or the one of the person the user answered.
 */
class ContactKeys(private val file: File) {
    /** [heard]: this person wrote to us with that key, and the user has not answered yet. */
    private data class Known(val key: String, val heard: Boolean)

    private val keys = ConcurrentHashMap<String, Known>()

    val isNew: Boolean = !file.isFile

    init {
        runCatching {
            if (file.isFile) file.readLines().map { it.split('\t') }.filter { it.size == 3 }.forEach { (u, k, h) -> keys[u] = Known(k, h == "1") }
        }.onFailure { Journal.w("eMule sécurité", "Clés des contacts illisibles : ${it.message}") }
    }

    fun has(user: String): Boolean = keys[user]?.heard == false

    /** Somebody else wrote first under this user hash. */
    fun differs(user: String, key: String?): Boolean = keys[user].let { it != null && it.key != key }

    fun of(user: String): String? = keys[user]?.key

    fun confirm(user: String, key: String) = put(user, Known(key, heard = false))

    /** A message signed with [key] was accepted. The first writer keeps the place: a second one is not that person. */
    fun heard(user: String, key: String) {
        if (keys[user] == null) put(user, Known(key, heard = true))
    }

    /** The user answers the person who wrote, or makes a friend of that person. */
    fun answered(user: String) {
        val k = keys[user] ?: return
        if (k.heard) put(user, k.copy(heard = false))
    }

    /** Whoever proved it was [user] is a stranger again; [all] false: only one the user never answered. */
    fun forget(user: String, all: Boolean) {
        if ((all || keys[user]?.heard == true) && keys.remove(user) != null) save()
    }

    /** The contacts of an earlier version keep the key we had for them. */
    fun adopt(users: Collection<String>, credits: Credits) {
        users.forEach { u -> credits.get(u).publicKey.takeIf { it.isNotEmpty() }?.let { keys.putIfAbsent(u, Known(hex(it), heard = false)) } }
        save()
    }

    private fun put(user: String, known: Known) {
        if (keys.put(user, known) == known) return
        if (keys.size > MAX) keys.entries.firstOrNull { it.value.heard && it.key != user }?.let { keys.remove(it.key) }
        save()
    }

    @Synchronized private fun save() {
        runCatching { file.writeTextAtomically(keys.entries.joinToString("\n") { listOf(it.key, it.value.key, if (it.value.heard) 1 else 0).joinToString("\t") }) }
            .onFailure { Journal.w("eMule sécurité", "Clés des contacts non enregistrées : ${it.message}") }
    }

    companion object {
        private const val MAX = 5_000

        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
