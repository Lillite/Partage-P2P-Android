package fr.lillite.partage.webui

import fr.lillite.partage.bittorrent.web.ApiKey
import fr.lillite.partage.bittorrent.web.PasswordHash
import fr.lillite.partage.bittorrent.web.WebAccess
import fr.lillite.partage.core.files.writeAtomically
import fr.lillite.partage.core.i18n.Texts
import fr.lillite.partage.core.security.PrivateStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The web interface's secrets (LE-5, LE-8): the full and guest passwords and the API keys, in one
 * file sealed by the Android Keystore ([seal], [open]), never in the settings file. A settings file
 * of an older version still holding the passwords in clear is read once ([migrate]), and its fields
 * are emptied only when the sealed file was read back the same.
 *
 * The passwords themselves are never kept, even sealed: only their slow hash (PBKDF2-HMAC-SHA512,
 * as qBittorrent, [PasswordHash]). A file of an earlier version that still holds them is hashed
 * the first time it is read, and its clear fields emptied.
 */
@Suppress("TooManyFunctions") // one per operation on the sealed file, each short
class WebUiSecrets(dir: File, private val seal: (ByteArray) -> ByteArray, private val open: (ByteArray) -> ByteArray) {
    @Serializable
    data class Key(val secret: String, val full: Boolean, val label: String = "", val created: Long = 0, val fromApi: Boolean = false)

    @Serializable
    data class State(
        /** Only in files of an earlier version: hashed and emptied as soon as read. */
        val password: String = "",
        val guest: String = "",
        val keys: List<Key> = emptyList(),
        /** « salt:hash » of the full account's password; "" = none chosen. */
        val hash: String = "",
        /** The guest's; "" = no guest account. */
        val guestHash: String = "",
    ) {
        val passwordSet: Boolean get() = PasswordHash.parse(hash) != null

        val guestSet: Boolean get() = PasswordHash.parse(guestHash) != null

        fun passwordHash(): PasswordHash? = PasswordHash.parse(hash)

        fun guestPasswordHash(): PasswordHash? = PasswordHash.parse(guestHash)
    }

    private val file = File(dir, "webui-secrets.bin")
    private val json = Json { ignoreUnknownKeys = true }

    /** Read failed (Keystore reset, file damaged): the interface stays closed rather than open without its password. */
    @Volatile var unreadable: Boolean = false
        private set

    // after unreadable, which read() sets
    private val _state = MutableStateFlow(hashed(read()))

    /** Changes at each save: the screen and the server follow it. */
    val state: StateFlow<State> = _state

    private fun read(): State = if (!file.isFile) {
        State()
    } else {
        runCatching { json.decodeFromString(State.serializer(), open(file.readBytes()).decodeToString()) }
            .onSuccess { unreadable = false }
            .onFailure { unreadable = true }
            .getOrDefault(State())
    }

    /** PN-7: tries again to read a file that did not open (a Keystore busy at the start of the phone); true when it is read. */
    @Synchronized fun reopen(): Boolean {
        if (unreadable) read().let { if (!unreadable) _state.value = hashed(it) }
        return !unreadable
    }

    /** What the sealed file holds is not known: nothing is written over it. */
    private fun needOpen() = check(reopen()) { Texts.get("webui.secrets.closed") }

    /** An earlier version's file: its clear passwords become hashes, written back at once. */
    private fun hashed(read: State): State {
        if (read.password.isEmpty() && read.guest.isEmpty()) return read
        val next = read.copy(
            password = "",
            guest = "",
            hash = read.password.takeIf { it.length >= WebAccess.MIN_PASSWORD }?.let { PasswordHash.of(it).encoded } ?: read.hash,
            guestHash = read.guest.takeIf { it.length >= WebAccess.MIN_PASSWORD && it != read.password }?.let { PasswordHash.of(it).encoded } ?: read.guestHash,
        )
        // kept as read (with its clear fields) if it cannot be written or read back the same: nothing is lost
        return runCatching { write(next) }.map { next }.getOrDefault(read)
    }

    private fun write(next: State) {
        val sealed = seal(json.encodeToString(State.serializer(), next).encodeToByteArray())
        file.writeAtomically(
            // read back before it replaces anything: a seal that cannot be opened never overwrites the good file
            verify = { new ->
                check(json.decodeFromString(State.serializer(), open(new.readBytes()).decodeToString()) == next) { "secrets relus différents" }
                if (unreadable) check(PrivateStore.keepUnreadable(file)) { Texts.get("webui.secrets.closed") }
            },
        ) { it.write(sealed) }
    }

    @Synchronized private fun save(next: State) {
        write(next)
        unreadable = false
        _state.value = next
    }

    /**
     * Same rules as the server ([WebAccess]): 8 characters, the guest's different from the full
     * one. An empty field keeps the password already chosen (it cannot be shown again: only its
     * hash is kept); [removeGuest] ends the guest account.
     *
     * The only way out of a file that never opens again (its key is lost): a new full password
     * starts over, and the file is kept aside.
     */
    @Synchronized fun setPasswords(password: String, guest: String, removeGuest: Boolean = false) {
        if (password.isEmpty()) needOpen() else reopen()
        val cur = _state.value
        val full = if (password.isEmpty()) cur.passwordHash() else null
        require(password.length >= WebAccess.MIN_PASSWORD || full != null) { "Mot de passe de 8 caractères minimum" }
        val keptGuest = if (guest.isEmpty() && !removeGuest) cur.guestPasswordHash() else null
        require((guest.isEmpty() || guest.length >= WebAccess.MIN_PASSWORD) && differ(password, guest, full, keptGuest)) {
            "Mot de passe invité : 8 caractères minimum, différent de l'autre"
        }
        val guestHash = when {
            guest.isNotEmpty() -> PasswordHash.of(guest).encoded
            removeGuest -> ""
            else -> cur.guestHash
        }
        save(cur.copy(password = "", guest = "", hash = if (password.isEmpty()) cur.hash else PasswordHash.of(password).encoded, guestHash = guestHash))
    }


    /** LE-5: a new key (32 random bytes), returned to be shown once. */
    @Synchronized fun newKey(full: Boolean, label: String, now: Long = System.currentTimeMillis(), fromApi: Boolean = false): String {
        needOpen()
        val secret = WebAccess.newKey()
        save(_state.value.copy(keys = _state.value.keys + Key(secret, full, label, now, fromApi)))
        return secret
    }

    @Synchronized fun removeKey(secret: String) {
        needOpen()
        save(_state.value.copy(keys = _state.value.keys.filter { it.secret != secret }))
    }

    /** app/rotateAPIKey: the key a client asked for replaces the one it asked for before. */
    @Synchronized fun rotateApiKey(now: Long = System.currentTimeMillis()): String {
        needOpen()
        save(_state.value.copy(keys = _state.value.keys.filter { !it.fromApi }))
        return newKey(full = true, label = "app/rotateAPIKey", now = now, fromApi = true)
    }

    /** app/deleteAPIKey: removes only the key that app/rotateAPIKey made. */
    @Synchronized fun deleteApiKey() {
        needOpen()
        save(_state.value.copy(keys = _state.value.keys.filter { !it.fromApi }))
    }

    fun apiKeys(): List<ApiKey> = _state.value.keys.map { ApiKey(it.secret, it.full) }

    /**
     * LE-8: passwords of an older settings file. Returns true when they are now sealed and read back
     * the same, so that the caller may empty the clear fields; false keeps them (nothing is lost).
     */
    @Synchronized fun migrate(password: String, guest: String): Boolean {
        if (password.isEmpty() && guest.isEmpty()) return true
        if (!reopen()) return false
        // the clear fields are emptied once sealed: a clear value seen again was written after, so it wins
        val cur = _state.value
        // the same password keeps its hash (a fresh salt each call would restart the interface every time)
        val hash = password.takeIf { it.length >= WebAccess.MIN_PASSWORD }?.let { sameOr(cur.hash, it) } ?: cur.hash
        val guestHash = guest.takeIf { it.length >= WebAccess.MIN_PASSWORD && it != password }?.let { sameOr(cur.guestHash, it) }.orEmpty()
        val next = cur.copy(password = "", guest = "", hash = hash, guestHash = guestHash)
        if (next == cur && file.isFile) return true
        return runCatching {
            save(next)
            val back = json.decodeFromString(State.serializer(), open(file.readBytes()).decodeToString())
            back.hash == hash && back.guestHash == guestHash && back.password.isEmpty()
        }.getOrDefault(false)
    }
}

/** The two passwords differ, each kept one known only by its hash ([full], [keptGuest]). */
private fun differ(password: String, guest: String, full: PasswordHash?, keptGuest: PasswordHash?): Boolean = when {
    guest.isEmpty() -> keptGuest == null || password.isEmpty() || !keptGuest.matches(password)
    password.isNotEmpty() -> guest != password
    else -> full?.matches(guest) == false
}

/** [encoded] when it is already the hash of [password], else a new hash. */
private fun sameOr(encoded: String, password: String): String =
    PasswordHash.parse(encoded)?.takeIf { it.matches(password) }?.encoded ?: PasswordHash.of(password).encoded
