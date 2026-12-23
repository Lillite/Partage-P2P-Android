package fr.lillite.partage.bittorrent.mutable

import java.net.URLDecoder

/**
 * LF-10: a BEP 46 link, « magnet:?xs=urn:btpk:<public key hex>&s=<salt hex> ». The salt is
 * optional. A name (« dn ») may follow, only shown.
 */
class MutableLink(val publicKey: ByteArray, val salt: ByteArray = ByteArray(0), val name: String = "") {
    init {
        require(publicKey.size == Bep44.PUBLIC_KEY_SIZE)
        require(salt.size <= Bep44.MAX_SALT)
    }

    val publicKeyHex: String get() = Bep44.hex(publicKey)
    val saltHex: String get() = Bep44.hex(salt)

    /** The DHT target this link reads (BEP 46 test vectors). */
    val targetHex: String get() = Bep44.hex(Bep44.target(publicKey, salt))

    /** Same key and same salt, whatever the name. */
    val key: String get() = "$publicKeyHex:$saltHex"

    fun toMagnet(): String = buildString {
        append("magnet:?xs=urn:btpk:").append(publicKeyHex)
        if (salt.isNotEmpty()) append("&s=").append(saltHex)
        if (name.isNotBlank()) append("&dn=").append(java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
    }

    override fun equals(other: Any?): Boolean = other is MutableLink && other.key == key
    override fun hashCode(): Int = key.hashCode()

    companion object {
        /** A BEP 46 link, or null for any other text (a usual magnet included). */
        fun parse(text: String): MutableLink? {
            val t = text.trim().takeIf { it.startsWith("magnet:?", ignoreCase = true) } ?: return null
            val params = t.substring(8).split('&').mapNotNull { p ->
                val i = p.indexOf('=')
                if (i <= 0) null else p.substring(0, i).lowercase() to runCatching { URLDecoder.decode(p.substring(i + 1), "UTF-8") }.getOrDefault(p.substring(i + 1))
            }
            val key = params.firstOrNull { it.first == "xs" && it.second.startsWith("urn:btpk:", ignoreCase = true) }
                ?.let { Bep44.unhex(it.second.substring(9)) }?.takeIf { it.size == Bep44.PUBLIC_KEY_SIZE } ?: return null
            val saltText = params.firstOrNull { it.first == "s" }?.second.orEmpty()
            val salt = if (saltText.isEmpty()) ByteArray(0) else Bep44.unhex(saltText)?.takeIf { it.size <= Bep44.MAX_SALT } ?: return null
            return MutableLink(key, salt, params.firstOrNull { it.first == "dn" }?.second.orEmpty())
        }

        /** True for a text that is a BEP 46 link, so that every magnet entry point can send it here. */
        fun isMutable(text: String): Boolean = parse(text) != null
    }
}
