package fr.lillite.partage.core.cast

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Ticket #287: the device authentication of CASTV2, as Chromium and Open Screen do it
 * (cast_auth_util.cc, cast_cert_validator.cc). The sender sends a nonce on the namespace
 * [NAMESPACE]; a real Google Cast device answers with its device certificate, the intermediates up
 * to one of Google's two Cast roots ([ROOTS], copied from Chromium's components/cast_certificate),
 * and a signature, made with the device key, over the nonce followed by the TLS certificate of this
 * very session. A device that has the key of a certificate signed by Google therefore vouches for
 * the TLS key it shows: a machine of the local network that answers in its place cannot sign.
 *
 * What is checked, as Chromium does: the chain to a Cast root at [now] (with Open Screen's grace for
 * long-lived device certificates whose intermediate expired), RSA keys of at least 2048 bits, CA and
 * key usage of each issuer, path lengths (the root's included), « digital signature » on the device
 * certificate and client authentication when it lists usages, the signature over nonce + TLS
 * certificate (SHA-256 asked, SHA-1 still accepted from older devices, like Chromium), the nonce
 * echoed when the device echoes one, and a TLS certificate of at most 4 days. Not checked: Google's
 * revocation list (Chromium takes it as optional for this exchange).
 */
@Suppress("TooManyFunctions") // one function per step of Chromium's check, each testable alone
object CastDeviceAuth {
    const val NAMESPACE = "urn:x-cast:com.google.cast.tp.deviceauth"

    /** What a Google-signed device says it is: its certificate's common name and whether it may play sound only. */
    data class Device(val name: String, val audioOnly: Boolean)

    /** The device answered, and the answer does not hold: a machine that is not the TV it claims to be. */
    class Refused(why: String) : GeneralSecurityException(why)

    /** The 16-byte nonce of one challenge. */
    fun nonce(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)

    /** DeviceAuthMessage { challenge { signature_algorithm = RSASSA_PKCS1v15, sender_nonce, hash_algorithm = SHA256 } }. */
    fun challenge(nonce: ByteArray): ByteArray {
        val c = ByteArrayOutputStream()
        Proto.varint(c, 1, RSASSA_PKCS1V15)
        Proto.bytes(c, 2, nonce)
        Proto.varint(c, 3, SHA256.toLong())
        return ByteArrayOutputStream().also { Proto.bytes(it, 1, c.toByteArray()) }.toByteArray()
    }

    /** The parts of an AuthResponse; [error] is the AuthError type when the device answered with one. */
    class Reply(
        val signature: ByteArray?,
        val deviceCert: ByteArray?,
        val intermediates: List<ByteArray>,
        val nonce: ByteArray?,
        val hash: Int,
        val error: Int?,
        /** signature_algorithm (field 4): RSASSA_PKCS1v15 (1) unless said otherwise. */
        val algorithm: Int = RSASSA_PKCS1V15.toInt(),
    )

    /** Reads a DeviceAuthMessage; throws [Refused] on a message that is none. */
    @Suppress("ThrowsCount") // each malformed part of the message says which one
    fun reply(bytes: ByteArray): Reply {
        val top = runCatching { Proto.fields(bytes) }.getOrElse { throw Refused("réponse d'authentification illisible") }
        top[3]?.firstOrNull()?.let { e ->
            val type = runCatching { Proto.fields(e as ByteArray)[1]?.firstOrNull() as? Long }.getOrNull()
            return Reply(null, null, emptyList(), null, SHA1, (type ?: 0L).toInt())
        }
        val r = top[2]?.firstOrNull() as? ByteArray ?: throw Refused("réponse d'authentification vide")
        val f = runCatching { Proto.fields(r) }.getOrElse { throw Refused("réponse d'authentification illisible") }
        return Reply(
            signature = f[1]?.firstOrNull() as? ByteArray,
            deviceCert = f[2]?.firstOrNull() as? ByteArray,
            intermediates = f[3].orEmpty().filterIsInstance<ByteArray>(),
            nonce = f[5]?.firstOrNull() as? ByteArray,
            hash = ((f[6]?.firstOrNull() as? Long) ?: SHA1.toLong()).toInt(),
            error = null,
            algorithm = ((f[4]?.firstOrNull() as? Long) ?: RSASSA_PKCS1V15).toInt(),
        )
    }

    /**
     * Checks [reply] to the challenge of [nonce] for the TLS certificate [peer] of the session: the
     * device on success, [Refused] when it does not hold. [roots] are Google's two Cast roots outside tests.
     */
    @Suppress("ThrowsCount") // each refused step of the proof says which one
    fun verify(reply: Reply, nonce: ByteArray, peer: X509Certificate, now: Date = Date(), roots: List<X509Certificate> = ROOTS): Device {
        if (reply.error != null) throw Refused("la télé refuse l'authentification (erreur ${reply.error})")
        val signature = reply.signature ?: throw Refused("signature absente")
        if (reply.algorithm != RSASSA_PKCS1V15.toInt()) throw Refused("algorithme de signature ${reply.algorithm} non pris en charge (seul RSASSA-PKCS1-v1_5 l'est, comme chez Chromium)")
        if (reply.intermediates.size > MAX_INTERMEDIATES) throw Refused("trop de certificats intermédiaires (${reply.intermediates.size})")
        val chain = listOf(reply.deviceCert ?: throw Refused("certificat de l'appareil absent")) + reply.intermediates
        val certs = chain.map { der -> parse(der) ?: throw Refused("certificat illisible") }
        // Chromium checks the nonce only when the device echoes it (older devices do not)
        if (reply.nonce != null && !java.security.MessageDigest.isEqual(reply.nonce, nonce)) throw Refused("le nonce renvoyé n'est pas celui envoyé")
        val peerDer = tlsChecked(peer, now)
        val device = chainOf(certs, now, roots)
        if (reply.hash != SHA256 && reply.hash != SHA1) throw Refused("algorithme de hachage ${reply.hash} inconnu")
        // what the device signs: the nonce it echoes (none from older devices), then this session's TLS certificate
        if (!signed(certs[0], reply.hash, (reply.nonce ?: ByteArray(0)) + peerDer, signature)) throw Refused("signature de la télé fausse sur son certificat TLS")
        return device
    }

    /**
     * As Chromium's VerifyTLSCertificate: a TLS certificate of at most 4 days, within its dates (a little
     * clock skew allowed), so an old certificate signed once cannot serve again where no nonce is echoed.
     */
    @Suppress("ThrowsCount") // each refused rule says which one
    private fun tlsChecked(peer: X509Certificate, now: Date): ByteArray {
        val life = peer.notAfter.time - peer.notBefore.time
        if (life < 0 || life > TimeUnit.DAYS.toMillis(MAX_PEER_DAYS)) throw Refused("certificat TLS valable plus de $MAX_PEER_DAYS jours")
        val skew = TimeUnit.MINUTES.toMillis(CLOCK_SKEW_MINUTES)
        if (now.time + skew < peer.notBefore.time || now.time - skew > peer.notAfter.time) throw Refused("certificat TLS de la télé hors de ses dates")
        return runCatching { peer.encoded }.getOrElse { throw Refused("certificat TLS illisible") }
    }

    /** RSASSA-PKCS1-v1_5 of [data] by the key of [cert], with SHA-256 or SHA-1 ([hash]). */
    internal fun signed(cert: X509Certificate, hash: Int, data: ByteArray, signature: ByteArray): Boolean = runCatching {
        Signature.getInstance(if (hash == SHA256) "SHA256withRSA" else "SHA1withRSA").run {
            initVerify(cert.publicKey)
            update(data)
            verify(signature)
        }
    }.getOrDefault(false)

    /** The device certificate [certs][0] chained by [certs] to one of [roots] at [now], or [Refused]. */
    @Suppress("ThrowsCount") // each refused step of the chain says which one
    internal fun chainOf(certs: List<X509Certificate>, now: Date, roots: List<X509Certificate> = ROOTS): Device {
        val leaf = certs.first()
        val path = path(leaf, certs.drop(1), roots) ?: throw Refused("chaîne de certificats sans racine Cast")
        // Open Screen: a device certificate made for ten years or more stays valid a while after its intermediate
        val at = if (path.all { valid(it, now) }) now else graceTime(path.dropLast(1), now) ?: throw Refused("certificats de la télé périmés")
        if (!path.all { valid(it, at) }) throw Refused("certificats de la télé périmés")
        checkUsages(path)
        val name = commonName(leaf) ?: throw Refused("certificat de l'appareil sans nom")
        return Device(name, path.any { AUDIO_ONLY in it.policies() })
    }

    /**
     * Leaf, intermediates, root: each signed by the next, found by name and key. A certificate that led
     * nowhere is not tried again, and the signature checks are capped: a forged pile of look-alike
     * intermediates cannot hold the thread.
     */
    private fun path(leaf: X509Certificate, pool: List<X509Certificate>, roots: List<X509Certificate>): List<X509Certificate>? {
        val candidates = pool.distinctBy { it.encoded.contentHashCode() to it.encoded.size }
        val dead = HashSet<X509Certificate>()
        var checks = 0
        fun signs(c: X509Certificate, issuer: X509Certificate): Boolean {
            if (++checks > MAX_SIGNATURE_CHECKS) throw Refused("chaîne de certificats trop embrouillée")
            return signedBy(c, issuer)
        }
        fun from(c: X509Certificate, used: List<X509Certificate>): List<X509Certificate>? {
            if (used.size > MAX_DEPTH) return null
            roots.firstOrNull { it.subjectX500Principal == c.issuerX500Principal && signs(c, it) }?.let { return used + c + it }
            val issuers = candidates.filter { it !in used && it !in dead && it !== c && it.subjectX500Principal == c.issuerX500Principal }
            for (i in issuers) {
                if (signs(c, i)) from(i, used + c)?.let { return it }
                dead += i
            }
            return null
        }
        return from(leaf, emptyList())
    }

    private fun signedBy(c: X509Certificate, issuer: X509Certificate): Boolean = runCatching { c.verify(issuer.publicKey) }.isSuccess

    private fun valid(c: X509Certificate, at: Date) = !at.before(c.notBefore) && !at.after(c.notAfter)

    /**
     * Open Screen's long-term grace (cast_cert_validator.cc): when the chain sent was made for more than 5
     * years each, the earliest end has passed and [now] is within 15 years of the device certificate's end,
     * the chain is checked 7 days before that earliest end.
     */
    private fun graceTime(certs: List<X509Certificate>, now: Date): Date? {
        val minEnd = certs.minOf { it.notAfter.time }
        val minLife = certs.minOf { it.notAfter.time - it.notBefore.time }
        val leafEnd = certs.first().notAfter.time
        val ok = minEnd <= now.time && now.time <= leafEnd + TimeUnit.DAYS.toMillis(MAX_GRACE_DAYS) && minLife > TimeUnit.DAYS.toMillis(MIN_LONG_DAYS)
        return if (ok) Date(minEnd - TimeUnit.DAYS.toMillis(GRACE_MARGIN_DAYS)) else null
    }

    /** RFC 5280 rules that matter here, as Chromium's path builder holds them. */
    @Suppress("ThrowsCount") // each RFC 5280 rule refused says which one
    private fun checkUsages(path: List<X509Certificate>) {
        path.forEach { c -> if ((c.publicKey as? RSAPublicKey)?.modulus?.bitLength()?.let { it >= MIN_RSA_BITS } != true) throw Refused("clé RSA de moins de $MIN_RSA_BITS bits") }
        val leaf = path.first()
        if (leaf.keyUsage?.getOrNull(0) != true) throw Refused("le certificat de l'appareil ne sert pas à signer")
        // an EKU that cannot be read is refused, not taken as absent; clientAuth only, as Chromium
        val eku = runCatching { leaf.extendedKeyUsage }.getOrElse { throw Refused("usages du certificat de l'appareil illisibles") }
        if (eku != null && CLIENT_AUTH !in eku) throw Refused("le certificat de l'appareil n'est pas fait pour s'authentifier")
        // a critical extension this check does not know is refused (RFC 5280, as Chromium's path builder)
        path.forEach { c -> if (!KNOWN_CRITICAL.containsAll(c.criticalExtensionOIDs.orEmpty())) throw Refused("extension critique inconnue dans la chaîne") }
        path.drop(1).forEachIndexed { i, ca ->
            // i intermediates stand between this CA and the device certificate
            if (ca.basicConstraints < 0) throw Refused("un émetteur de la chaîne n'est pas une autorité")
            if (ca.keyUsage != null && ca.keyUsage.getOrNull(KEY_CERT_SIGN) != true) throw Refused("un émetteur de la chaîne ne peut pas signer de certificat")
            if (ca.basicConstraints < i) throw Refused("chaîne plus longue que ce qu'un émetteur permet")
        }
    }

    private fun X509Certificate.policies(): List<String> {
        val der = getExtensionValue(POLICIES) ?: return emptyList()
        // OCTET STRING { SEQUENCE OF PolicyInformation { OID, … } }: the OIDs are what matter
        return runCatching { Der.policyOids(der) }.getOrElse { throw Refused("politiques de certificat illisibles") }
    }

    /** The CN of the subject (RFC 2253 form, its escapes undone); null when it has none. */
    internal fun commonName(c: X509Certificate): String? {
        val name = c.subjectX500Principal.getName(javax.security.auth.x500.X500Principal.RFC2253)
        // a CN that is one value of a multi-valued RDN stops at its « + »; a hex (#…) value is not a name
        val raw = Regex("""(?:^|[,+])CN=((?:\\.|[^,+\\])*)""").find(name)?.groupValues?.get(1) ?: return null
        if (raw.startsWith("#")) return null
        return Regex("""\\(.)""").replace(raw) { it.groupValues[1] }.takeIf { it.isNotEmpty() }
    }

    private fun parse(der: ByteArray): X509Certificate? =
        runCatching { CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate }.getOrNull()

    /** Google's Cast roots, as Chromium ships them (Cast Root CA, Eureka Root CA). */
    val ROOTS: List<X509Certificate> by lazy {
        // absolute names: R8 may move the class to another package
        listOf("/fr/lillite/partage/core/cast/cast-root-ca.der", "/fr/lillite/partage/core/cast/eureka-root-ca.der").map { name ->
            requireNotNull(CastDeviceAuth::class.java.getResourceAsStream(name)) { "racine Cast $name absente" }.use { s -> requireNotNull(parse(s.readBytes())) }
        }
    }

    private const val NONCE_BYTES = 16
    private const val RSASSA_PKCS1V15 = 1L
    const val SHA1 = 0
    const val SHA256 = 1
    private const val MAX_PEER_DAYS = 4L
    private const val MAX_DEPTH = 6
    private const val MAX_INTERMEDIATES = 8
    private const val MAX_SIGNATURE_CHECKS = 32
    private const val CLOCK_SKEW_MINUTES = 10L
    private const val MIN_RSA_BITS = 2048
    private const val MIN_LONG_DAYS = 5 * 365L
    private const val MAX_GRACE_DAYS = 15 * 365L
    private const val GRACE_MARGIN_DAYS = 7L
    private const val KEY_CERT_SIGN = 5
    private const val CLIENT_AUTH = "1.3.6.1.5.5.7.3.2"

    /** keyUsage, subjectAltName, basicConstraints, nameConstraints, certificatePolicies, policyConstraints, extKeyUsage, inhibitAnyPolicy. */
    private val KNOWN_CRITICAL = setOf("2.5.29.15", "2.5.29.17", "2.5.29.19", "2.5.29.30", "2.5.29.32", "2.5.29.36", "2.5.29.37", "2.5.29.54")
    private const val POLICIES = "2.5.29.32"
    private const val AUDIO_ONLY = "1.3.6.1.4.1.11129.2.5.2"

    /** The few protobuf rules these messages need (varints and length-delimited fields). */
    internal object Proto {
        fun varint(b: ByteArrayOutputStream, field: Int, v: Long) {
            write(b, (field shl 3).toLong())
            write(b, v)
        }

        fun bytes(b: ByteArrayOutputStream, field: Int, v: ByteArray) {
            write(b, (field shl 3 or 2).toLong())
            write(b, v.size.toLong())
            b.write(v)
        }

        private fun write(b: ByteArrayOutputStream, value: Long) {
            var v = value
            while (v and 0x7FL.inv() != 0L) {
                b.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            b.write(v.toInt())
        }

        /** Field number → its values (Long for a varint, ByteArray for a length-delimited one). */
        fun fields(bytes: ByteArray): Map<Int, List<Any>> {
            val out = HashMap<Int, MutableList<Any>>()
            var i = 0
            fun varint(): Long {
                var shift = 0
                var v = 0L
                while (true) {
                    require(i < bytes.size) { "protobuf tronqué" }
                    val c = bytes[i++].toInt() and 0xFF
                    v = v or ((c and 0x7F).toLong() shl shift)
                    if (c and 0x80 == 0) return v
                    shift += 7
                    require(shift <= 63) { "entier protobuf trop long" }
                }
            }
            while (i < bytes.size) {
                val key = varint()
                val field = (key ushr 3).toInt()
                val value: Any? = when ((key and 7).toInt()) {
                    0 -> varint()

                    2 -> {
                        val n = varint()
                        require(n in 0..(bytes.size - i).toLong()) { "longueur protobuf invalide" }
                        bytes.copyOfRange(i, i + n.toInt()).also { i += n.toInt() }
                    }

                    5 -> null.also { i += 4 }

                    1 -> null.also { i += 8 }

                    else -> throw IllegalArgumentException("type de champ protobuf inconnu")
                }
                require(i <= bytes.size) { "protobuf tronqué" }
                if (value != null) out.getOrPut(field) { ArrayList() } += value
            }
            return out
        }
    }

    /** Just enough DER to read the OIDs of a certificatePolicies extension. */
    internal object Der {
        fun policyOids(ext: ByteArray): List<String> {
            val inner = tlv(ext, 0).let { (start, len) -> ext.copyOfRange(start, start + len) } // OCTET STRING
            val (seqStart, seqLen) = tlv(inner, 0) // SEQUENCE OF PolicyInformation
            val out = ArrayList<String>()
            var i = seqStart
            while (i < seqStart + seqLen) {
                val (piStart, piLen) = tlv(inner, i)
                val (oidStart, oidLen) = tlv(inner, piStart)
                if (inner[piStart].toInt() == OID_TAG) out += oid(inner.copyOfRange(oidStart, oidStart + oidLen))
                i = piStart + piLen
            }
            return out
        }

        /** The content's start and length of the TLV at [at]. */
        private fun tlv(b: ByteArray, at: Int): Pair<Int, Int> {
            var i = at + 1
            val first = b[i++].toInt() and 0xFF
            val len = if (first < 0x80) {
                first
            } else {
                var n = 0
                repeat(first and 0x7F) { n = (n shl 8) or (b[i++].toInt() and 0xFF) }
                n
            }
            require(len >= 0 && i + len <= b.size) { "DER invalide" }
            return i to len
        }

        private fun oid(b: ByteArray): String {
            val parts = ArrayList<Long>()
            var v = 0L
            b.forEach { x ->
                v = (v shl 7) or (x.toLong() and 0x7F)
                if (x.toInt() and 0x80 == 0) {
                    parts += v
                    v = 0
                }
            }
            val first = parts.first()
            val head = if (first < 80) listOf(first / 40, first % 40) else listOf(2L, first - 80)
            return (head + parts.drop(1)).joinToString(".")
        }

        private const val OID_TAG = 0x06
    }
}
