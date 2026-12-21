package fr.lillite.partage.core.security

import fr.lillite.partage.core.i18n.Texts
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * One-time codes of an authenticator app (CF-84), RFC 6238 (TOTP, HMAC-SHA1, 30 s, 6 digits):
 * what Google Authenticator, Aegis, FreeOTP, 2FAS… expect. The secret is shown once, as text
 * and as an « otpauth:// » link, and kept sealed in the app.
 */
object Totp {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    const val STEP_S = 30L
    const val DIGITS = 6

    /** A new random secret, 160 bits, in Base32 (32 characters). */
    fun newSecret(random: SecureRandom = SecureRandom()): String = base32(ByteArray(20).also(random::nextBytes))

    fun base32(b: ByteArray): String {
        val sb = StringBuilder()
        var buf = 0; var bits = 0
        for (x in b) {
            buf = (buf shl 8) or (x.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(ALPHABET[(buf shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(ALPHABET[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }

    fun decodeBase32(s: String): ByteArray {
        val clean = s.uppercase().filter { it != '=' && !it.isWhitespace() && it != '-' }
        val out = java.io.ByteArrayOutputStream()
        var buf = 0; var bits = 0
        for (c in clean) {
            val v = ALPHABET.indexOf(c)
            require(v >= 0) { Texts.get("totp.badChar", c) }
            buf = (buf shl 5) or v; bits += 5
            if (bits >= 8) { out.write((buf shr (bits - 8)) and 0xFF); bits -= 8 }
        }
        return out.toByteArray()
    }

    /** The code for a time step (RFC 4226 dynamic truncation). */
    fun code(key: ByteArray, counter: Long, digits: Int = DIGITS, algorithm: String = "HmacSHA1"): String {
        val mac = Mac.getInstance(algorithm).apply { init(SecretKeySpec(key, algorithm)) }
        val h = mac.doFinal(java.nio.ByteBuffer.allocate(8).putLong(counter).array())
        val o = h[h.size - 1].toInt() and 0x0F
        val bin = ((h[o].toInt() and 0x7F) shl 24) or ((h[o + 1].toInt() and 0xFF) shl 16) or
            ((h[o + 2].toInt() and 0xFF) shl 8) or (h[o + 3].toInt() and 0xFF)
        var mod = 1; repeat(digits) { mod *= 10 }
        return (bin % mod).toString().padStart(digits, '0')
    }

    fun codeAt(secret: String, timeMs: Long): String = code(decodeBase32(secret), Math.floorDiv(timeMs / 1000, STEP_S))

    /**
     * Accepts the code of the current 30 s step or of the one before or after (clocks drift).
     * [lastStep]: the step of the last code accepted; a code is never accepted twice.
     * Returns the step accepted, or null.
     */
    fun verify(secret: String, given: String, timeMs: Long, lastStep: Long = Long.MIN_VALUE): Long? {
        val g = given.filter { it.isDigit() }
        if (g.length != DIGITS) return null
        val key = runCatching { decodeBase32(secret) }.getOrNull() ?: return null
        val now = Math.floorDiv(timeMs / 1000, STEP_S)
        for (step in now - 1..now + 1) {
            if (step <= lastStep) continue
            if (constantEquals(code(key, step), g)) return step
        }
        return null
    }

    /** The link an authenticator app reads (QR code or tap): « otpauth://totp/… ». */
    fun uri(secret: String, account: String, issuer: String = "Partage P2P"): String {
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return "otpauth://totp/${enc(issuer)}:${enc(account)}?secret=$secret&issuer=${enc(issuer)}&algorithm=SHA1&digits=$DIGITS&period=$STEP_S"
    }

    private fun constantEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].code xor b[i].code)
        return r == 0
    }
}
