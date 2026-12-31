package fr.lillite.partage.core.backup

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What a device asks of a [Handover.Server] (method, route, item), encrypted with the key of the QR code. */
internal object HandoverRequest {
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private val KIND = "demande".toByteArray()

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        updateAAD(KIND)
    }

    fun seal(key: ByteArray, method: String, route: String, name: String, random: SecureRandom = SecureRandom()): String {
        val nonce = ByteArray(NONCE).also(random::nextBytes)
        val asked = listOf(method, route, name).joinToString("\n").toByteArray()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(asked))
    }

    /** The item named by [sealed], or null when it was not made with [key] for this [method] and [route]. */
    fun open(key: ByteArray, method: String, route: String, sealed: String): String? = runCatching {
        val all = Base64.getUrlDecoder().decode(sealed)
        val asked = String(cipher(Cipher.DECRYPT_MODE, key, all.copyOf(NONCE)).doFinal(all, NONCE, all.size - NONCE))
        val (m, r, name) = asked.split('\n', limit = 3)
        name.takeIf { m == method && r == route }
    }.getOrNull()
}
