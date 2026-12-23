package fr.lillite.partage.bittorrent.web

import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Basic sends the password with every request, and a slow hash takes a noticeable part of a second on a phone: a
 * password already checked is remembered by its HMAC under a key that lives only in memory, never
 * in clear and never on disk (at most [MAX] of them). Only right passwords are kept: a wrong one
 * is checked again, and counted, each time.
 */
internal class BasicSeen(random: SecureRandom = SecureRandom()) {
    /** HMAC → (the access it was checked against, full, guest). */
    private val seen = ConcurrentHashMap<String, Triple<WebAccess, Boolean, Boolean>>()
    private val key = ByteArray(32).also(random::nextBytes)

    /** (full, guest) for [password] against [a]; an answer found for another access (an older password) never counts. */
    fun check(password: String, a: WebAccess): Pair<Boolean, Boolean> {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        val id = mac.doFinal(password.toByteArray()).joinToString("") { "%02x".format(it) }
        seen[id]?.takeIf { it.first === a }?.let { return it.second to it.third }
        val full = a.isFull(password)
        val result = full to (!full && a.isGuest(password))
        if (result.first || result.second) {
            if (seen.size >= MAX) seen.clear()
            seen[id] = Triple(a, result.first, result.second)
        }
        return result
    }

    /** A new password or key: nothing checked before counts. */
    fun forget() = seen.clear()

    private companion object {
        const val MAX = 8
    }
}
