package fr.lillite.partage.tribler

import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.asn1.sec.SECObjectIdentifiers
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.crypto.digests.SHA1Digest
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECNamedDomainParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.signers.ECDSASigner
import org.bouncycastle.crypto.util.SubjectPublicKeyInfoFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

/**
 * DG-68: py-ipv8's bootstrap servers sign with an old M2Crypto key (tracker_service.py:
 * generate_key("very-low"), sect163k1). Their answer is read for the peer it introduces, the server
 * is never kept as a peer, and a false signature or another curve is still refused.
 */
class TriblerBootstrapKeyTest {
    private val prefix = Packets.prefix(ContentDiscovery.COMMUNITY_ID)

    /** A signature made by OpenSSL 3 (`openssl dgst -sha1 -sign`, sect163k1), r then s on 21 octets each. */
    @Test fun anOpenSslSignatureIsVerified() {
        val key = Ipv8EcPublicKey.fromDer(hex(DER))
        assertNotNull(key)
        assertEquals(42, key!!.signatureLen)
        val message = "py-ipv8 tracker answer".toByteArray()
        assertTrue(key.verify(message, hex(SIGNATURE)))
        assertFalse(key.verify("py-ipv8 tracker answeR".toByteArray(), hex(SIGNATURE)))
        assertFalse(key.verify(message, hex(SIGNATURE).copyOf(41)))
    }

    @Test fun onlyPyIpv8CurvesAreAccepted() {
        assertNull(Ipv8EcPublicKey.fromDer(ByteArray(0)))
        assertNull(Ipv8EcPublicKey.fromDer(ByteArray(300) { 0x30 }))
        assertNull(Ipv8EcPublicKey.fromDer(hex(DER).copyOf(40)))
        // a P-256 key: a curve py-ipv8 never makes
        val p256 = ECNamedDomainParameters(X9ObjectIdentifiers.prime256v1, org.bouncycastle.asn1.x9.ECNamedCurveTable.getByOID(X9ObjectIdentifiers.prime256v1))
        assertNull(Ipv8EcPublicKey.fromDer(der(generate(p256))))
        // nor a larger binary curve of py-ipv8 (« high »): the servers use sect163k1, and sect571r1 costs 4 ms a check
        val high = ECNamedDomainParameters(SECObjectIdentifiers.sect571r1, SECNamedCurves.getByOID(SECObjectIdentifiers.sect571r1))
        assertNull(Ipv8EcPublicKey.fromDer(der(generate(high))))
        // and the Ed25519 keys of Tribler's users are not read as such
        assertNull(Ipv8EcPublicKey.fromDer(Ipv8PrivateKey.generate().public.bin))
    }

    @Test(timeout = 20_000)
    fun aBootstrapAnswerIntroducesAPeerButIsNotOne() {
        Probe().use { server ->
            Probe().use { introduced ->
                val n = Ipv8Node(Ipv8PrivateKey.generate(), 0).apply { start() }
                n.use {
                    val cd = ContentDiscovery(n, TriblerStore(10), bootstrap = { listOf(server.address) })
                    // an answer from an address never asked is not even checked
                    cd.onPacket(introduced.address, ecSigned(generate(SECT163K1), Discovery.introResponse(1, Discovery.IntroResponse(
                        InetSocketAddress(InetAddress.getLoopbackAddress(), n.localPort), NO_ADDRESS, NO_ADDRESS, NO_ADDRESS, server.address, 1, false, false, false, false,
                    ))))
                    cd.step()
                    val asked = server.receiveAll().single { Packets.msgId(it) == Discovery.INTRO_REQUEST }
                    val id = Discovery.readIntroRequest(Packets.openSigned(asked)!!.body, false).identifier
                    val me = InetSocketAddress(InetAddress.getLoopbackAddress(), n.localPort)
                    val resp = Discovery.IntroResponse(me, NO_ADDRESS, NO_ADDRESS, NO_ADDRESS, introduced.address, id, false, false, false, false)
                    val tracker = generate(SECT163K1)
                    // a false signature first: nothing
                    val forged = ecSigned(tracker, Discovery.introResponse(1, resp)).also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }
                    cd.onPacket(server.address, forged)
                    cd.step()
                    cd.step()
                    assertTrue(introduced.receiveAll().none { Packets.msgId(it) == Discovery.INTRO_REQUEST })
                    // the real answer: the introduced address is walked to, the server is no peer of ours
                    cd.onPacket(server.address, ecSigned(tracker, Discovery.introResponse(2, resp)))
                    assertEquals(0, cd.peerCount())
                    cd.step()
                    cd.step()
                    assertTrue(introduced.receiveAll().any { Packets.msgId(it) == Discovery.INTRO_REQUEST })
                }
            }
        }
    }

    private class Probe : AutoCloseable {
        val socket = DatagramSocket(0, InetAddress.getLoopbackAddress()).apply { soTimeout = 1_000 }
        val address = InetSocketAddress(InetAddress.getLoopbackAddress(), socket.localPort)

        fun receiveAll(): List<ByteArray> = buildList {
            while (true) {
                val p = DatagramPacket(ByteArray(2048), 2048)
                if (runCatching { socket.receive(p) }.isFailure) break
                add(p.data.copyOf(p.length))
            }
        }

        override fun close() = socket.close()
    }

    /** A message signed as py-ipv8's tracker signs it: key in DER, ECDSA over the SHA-1, r then s. */
    private fun ecSigned(key: ECPrivateKeyParameters, body: ByteArray): ByteArray {
        val unsigned = WireWriter().bytes(prefix).u8(Discovery.INTRO_RESPONSE).varlenH(der(key)).bytes(body).toByteArray()
        val d = SHA1Digest().apply { update(unsigned, 0, unsigned.size) }
        val hash = ByteArray(d.digestSize).also { d.doFinal(it, 0) }
        val (r, s) = ECDSASigner().apply { init(true, key) }.generateSignature(hash)
        val half = (key.parameters.curve.fieldSize + 7) / 8
        return unsigned + fixed(r, half) + fixed(s, half)
    }

    private fun fixed(v: BigInteger, len: Int): ByteArray {
        val b = v.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        return ByteArray(len - b.size) + b
    }

    private fun generate(params: ECNamedDomainParameters): ECPrivateKeyParameters =
        ECKeyPairGenerator().apply { init(ECKeyGenerationParameters(params, SecureRandom())) }.generateKeyPair().private as ECPrivateKeyParameters

    private fun der(key: ECPrivateKeyParameters): ByteArray {
        val p = key.parameters as ECNamedDomainParameters
        val pub = org.bouncycastle.crypto.params.ECPublicKeyParameters(p.g.multiply(key.d).normalize(), p)
        return SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(pub).encoded
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private companion object {
        val SECT163K1 = ECNamedDomainParameters(SECObjectIdentifiers.sect163k1, SECNamedCurves.getByOID(SECObjectIdentifiers.sect163k1))
        const val DER = "3040301006072a8648ce3d020106052b81040001032c0004028655f0cc1e8d433c6abf8b18ff0702bb12d6379503570c2cb3e2fc7c7a0e75e3119ab4c590b1850fe7"
        const val SIGNATURE = "03ae8a47bb2c2da1d1d5a1a8f37fabf245c18f233d007d36916be74b9f30fa78301b5386b6c4108212b5"
    }
}
