package fr.lillite.partage.core.cast

import java.io.ByteArrayOutputStream
import java.security.Signature
import java.security.cert.X509Certificate

/**
 * #287: how the fake Chromecast answers the device authentication challenge. [ERROR] is what a
 * receiver says when it does not take part (AuthError), the default, so the fingerprint rule decides.
 */
internal enum class FakeCastAuth {
    ERROR, VALID, FALSE_SIGNATURE, SILENT,

    /** A deviceauth frame whose content is no protobuf. */
    GARBLED,

    /** A frame announced, then one byte every two seconds. */
    DRIP,
}

/** The AuthResponse of a device of [pki] for [challenge], over the TLS certificate [tls] of the receiver. */
internal fun fakeAuthReply(pki: CastTestTls.DevicePki, challenge: ByteArray, tls: X509Certificate, falseSignature: Boolean): ByteArray {
    val c = CastDeviceAuth.Proto.fields(challenge)[1]!!.first() as ByteArray
    val nonce = CastDeviceAuth.Proto.fields(c)[2]!!.first() as ByteArray
    val sig = Signature.getInstance("SHA256withRSA").run {
        initSign(pki.key)
        update(nonce + tls.encoded)
        sign()
    }
    if (falseSignature) sig[sig.size / 2] = (sig[sig.size / 2].toInt() xor 1).toByte()
    val r = ByteArrayOutputStream()
    CastDeviceAuth.Proto.bytes(r, 1, sig)
    CastDeviceAuth.Proto.bytes(r, 2, pki.chain[0].encoded)
    pki.chain.drop(1).forEach { CastDeviceAuth.Proto.bytes(r, 3, it.encoded) }
    CastDeviceAuth.Proto.varint(r, 4, 1)
    CastDeviceAuth.Proto.bytes(r, 5, nonce)
    CastDeviceAuth.Proto.varint(r, 6, CastDeviceAuth.SHA256.toLong())
    return ByteArrayOutputStream().also { CastDeviceAuth.Proto.bytes(it, 2, r.toByteArray()) }.toByteArray()
}

/** AuthError { INTERNAL_ERROR } in a DeviceAuthMessage. */
internal val FAKE_AUTH_ERROR = byteArrayOf(0x1A, 0x02, 0x08, 0x00)
