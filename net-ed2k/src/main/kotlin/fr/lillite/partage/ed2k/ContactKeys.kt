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

    /** The key each user proved last, for « not spam » (this run only). */
    private val shown = ConcurrentHashMap<String, String>()

    val isNew: Boolean = !file.isFile

    init {
        runCatching {
            if (file.isFile) file.readLines().map { it.split('\t') }.filter { it.size == 3 }.forEach { (u, k, h) -> keys[u] = Known(k, h == "1") }
        }.onFailure { Journal.w("eMule sécurité", "Clés des contacts illisibles : ${it.message}") }
    }

    fun has(user: String): Boolean = keys[user]?.heard == false
    fun matches(user: String, key: ByteArray): Boolean = keys[user].let { it != null && !it.heard && it.key == hex(key) }

    fun confirm(user: String, key: ByteArray) = put(user, Known(hex(key), heard = false))

    fun proved(user: String, key: ByteArray) {
        if (shown.size > MAX_SHOWN) shown.clear()
        shown[user] = hex(key)
    }

    /** A message of [user] was accepted. */
    fun heard(user: String) {
        val key = shown[user] ?: return
        if (!has(user)) put(user, Known(key, heard = true))
    }

    /** The user answers [user], or makes a friend of the person who wrote. */
    fun answered(user: String) {
        val k = keys[user] ?: return
        if (k.heard) put(user, k.copy(heard = false))
    }

    /** The conversation is deleted unanswered: that person is a stranger again. */
    fun forget(user: String) {
        if (keys[user]?.heard == true && keys.remove(user) != null) save()
    }

    /** The user vouches for whoever wrote last under this user hash: it may have a new key. */
    fun vouch(user: String) {
        val key = shown[user]
        if (key != null) put(user, Known(key, heard = false)) else if (keys.remove(user) != null) save()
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
        runCatching { file.writeTextAtomically(keys.entries.joinToString("") { "${it.key}\t${it.value.key}\t${if (it.value.heard) 1 else 0}\n" }) }
            .onFailure { Journal.w("eMule sécurité", "Clés des contacts non enregistrées : ${it.message}") }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX = 5_000
        const val MAX_SHOWN = 2_000
    }
}
