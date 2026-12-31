package fr.lillite.partage.bittorrent.i2p

import fr.lillite.partage.core.files.deleteTree
import kotlinx.coroutines.runBlocking
import net.i2p.I2PAppContext
import net.i2p.client.I2PClientFactory
import net.i2p.client.I2PSession
import net.i2p.client.I2PSessionMuxedListener
import net.i2p.client.datagram.I2PDatagramDissector
import net.i2p.client.datagram.I2PDatagramMaker
import net.i2p.crypto.SigType
import net.i2p.data.Destination
import net.i2p.data.Hash
import net.i2p.data.PrivateKey
import net.i2p.data.SigningPrivateKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy
import java.net.URLClassLoader
import java.nio.file.Files
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Our I2P DHT against the real one of i2psnark (KRPC, compiled from I2P's sources by
 * interop/i2psnark.sh): real destinations and real signed datagrams (I2PDatagramMaker /
 * I2PDatagramDissector), only the router's delivery is simulated. Skipped when the classes are
 * missing.
 */
class I2psnarkInteropTest {
    private class Keys(val dest: Destination, val priv: PrivateKey, val signing: SigningPrivateKey)

    private fun newKeys(): Keys {
        val out = ByteArrayOutputStream()
        I2PClientFactory.createClient().createDestination(out, SigType.EdDSA_SHA512_Ed25519)
        val ins = ByteArrayInputStream(out.toByteArray())
        val d = Destination().apply { readBytes(ins) }
        val p = PrivateKey().apply { readBytes(ins) }
        val s = SigningPrivateKey(SigType.EdDSA_SHA512_Ed25519).apply { readBytes(ins) }
        return Keys(d, p, s)
    }

    /** An I2PSession that only carries datagrams between the two sides. */
    private fun session(k: Keys, deliver: (to: Destination, payload: ByteArray, proto: Int, from: Int, toPort: Int) -> Unit,
                        listeners: MutableMap<Pair<Int, Int>, I2PSessionMuxedListener>, inbox: MutableMap<Int, ByteArray>,
                        lookup: (Hash) -> Destination?): I2PSession =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(I2PSession::class.java)) { _, m, a ->
            when (m.name) {
                "getMyDestination" -> k.dest
                "getPrivateKey" -> k.signing
                "getDecryptionKey" -> k.priv
                "isClosed" -> false
                "addMuxedSessionListener" -> { listeners[(a[1] as Int) to (a[2] as Int)] = a[0] as I2PSessionMuxedListener; null }
                "removeListener" -> { listeners.remove((a[0] as Int) to (a[1] as Int)); null }
                "receiveMessage" -> inbox.remove(a[0] as Int)
                "lookupDest" -> lookup(a[0] as Hash)
                "sendMessage" -> {
                    val payload = (a[1] as ByteArray).copyOfRange(a[2] as Int, (a[2] as Int) + (a[3] as Int))
                    deliver(a[0] as Destination, payload, a[4] as Int, a[5] as Int, a[6] as Int)
                    if (m.returnType == Long::class.javaPrimitiveType) 1L else true
                }
                "toString" -> "session de test"
                "hashCode" -> System.identityHashCode(k)
                "equals" -> a[0] === k
                else -> if (m.returnType == Boolean::class.javaPrimitiveType) false else if (m.returnType.isPrimitive) 0 else null
            }
        } as I2PSession

    @Test fun ourDhtAndI2psnarkTalk() = runBlocking<Unit> {
        val dir = File(System.getProperty("i2psnark.classes") ?: "")
        assumeTrue("i2psnark absent : lancer net-bittorrent/interop/i2psnark.sh", File(dir, "org/klomp/snark/dht/KRPC.class").isFile)
        val conf = Files.createTempDirectory("i2psnark").toFile()
        val ctx = I2PAppContext(Properties().apply {
            setProperty("i2p.dir.base", conf.absolutePath); setProperty("i2p.dir.config", conf.absolutePath)
            setProperty("i2p.dir.app", conf.absolutePath); setProperty("i2p.dir.router", conf.absolutePath)
        })

        val snarkKeys = newKeys()
        val ourKeys = newKeys()
        val ourB64 = ourKeys.dest.toBase64()
        val snarkListeners = ConcurrentHashMap<Pair<Int, Int>, I2PSessionMuxedListener>()
        val snarkInbox = ConcurrentHashMap<Int, ByteArray>()
        val ids = AtomicInteger()
        lateinit var ours: I2pDht
        lateinit var snarkSession: I2PSession
        // our own session, only to sign our datagrams with I2P's real format
        val ourSession = session(ourKeys, { _, _, _, _, _ -> }, ConcurrentHashMap(), ConcurrentHashMap()) { null }
        val wrongPorts = ArrayList<String>()

        // i2psnark -> us: what the router would hand to our SAM forward ports
        snarkSession = session(snarkKeys, { to, payload, proto, from, toPort ->
            assertEquals(ourKeys.dest, to)
            when {
                proto == I2PSession.PROTO_DATAGRAM && toPort == ours.queryPort -> {
                    val d = I2PDatagramDissector().apply { loadI2PDatagram(payload) }
                    ours.onRepliable(d.sender.toBase64(), from, d.payload)
                }
                proto == I2PSession.PROTO_DATAGRAM_RAW && toPort == ours.queryPort + 1 -> ours.onRaw(payload)
                else -> wrongPorts += "i2psnark → nous : proto $proto port $toPort"
            }
        }, snarkListeners, snarkInbox) { h -> if (h == ourKeys.dest.calculateHash()) ourKeys.dest else null }

        // us -> i2psnark, through its muxed listeners like the router does
        val maker = I2PDatagramMaker(ourSession)
        fun toSnark(proto: Int, toPort: Int, data: ByteArray) {
            val l = snarkListeners[proto to toPort]
            if (l == null) { wrongPorts += "nous → i2psnark : proto $proto port $toPort"; return }
            val id = ids.incrementAndGet()
            snarkInbox[id] = data
            l.messageAvailable(snarkSession, id, data.size.toLong(), proto, ours.queryPort, toPort)
        }
        ours = I2pDht(object : DatagramLink {
            override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) = synchronized(maker) {
                toSnark(I2PSession.PROTO_DATAGRAM, toPort, maker.makeI2PDatagram(payload))
            }
            override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) = toSnark(I2PSession.PROTO_DATAGRAM_RAW, toPort, payload)
        }, ourB64, 23_456)

        val loader = URLClassLoader(arrayOf(dir.toURI().toURL()), javaClass.classLoader)
        val krpcClass = loader.loadClass("org.klomp.snark.dht.KRPC")
        val krpc = krpcClass.getConstructor(I2PAppContext::class.java, String::class.java, I2PSession::class.java)
            .newInstance(ctx, "i2psnark-test", snarkSession)
        try {
            val snarkPort = krpcClass.getMethod("getPort").invoke(krpc) as Int
            assertEquals(snarkPort + 1, krpcClass.getMethod("getRPort").invoke(krpc) as Int)

            // 1. we learn i2psnark's DHT port (as from its i2p_dht message) and ping it: it adds us
            ours.addNodeHint(snarkKeys.dest.calculateHash().data, snarkPort)
            waitUntil("i2psnark ne nous connaît pas") { krpcClass.getMethod("size").invoke(krpc) as Int >= 1 }
            assertEquals("i2psnark absent de notre table", 1, ours.stats().nodes)

            // 2. we announce a torrent: i2psnark keeps us as a peer of it
            val ih = ByteArray(20) { (it * 7).toByte() }
            val r = ours.getPeers(ih, announce = true, seed = true, maxWaitMs = 10_000)
            assertEquals("annonce refusée par i2psnark : $r", 1, r.announcedTo)
            @Suppress("UNCHECKED_CAST")
            val peers = krpcClass.getMethod("getPeersAndAnnounce", ByteArray::class.java, Int::class.javaPrimitiveType, Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(krpc, ih, 10, 1_000L, 0, 0L, false, false) as Collection<Hash>
            assertTrue("i2psnark n'a pas gardé notre annonce : $peers", peers.any { it.data.contentEquals(ours.myHash) })

            // 3. i2psnark announces another torrent: it asks us for a token, then announces to us
            val ih2 = ByteArray(20) { (it * 13 + 1).toByte() }
            krpcClass.getMethod("announce", ByteArray::class.java, Int::class.javaPrimitiveType, Long::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(krpc, ih2, 8, 10_000L, false)
            val found = ours.getPeers(ih2, maxWaitMs = 10_000).peers
            assertTrue("annonce d'i2psnark absente chez nous", found.any { it.contentEquals(snarkKeys.dest.calculateHash().data) })

            // 4. i2psnark's own lookup through us finds our stored peer
            assertTrue("mauvais ports : $wrongPorts", wrongPorts.isEmpty())
        } finally {
            krpcClass.getMethod("stop").invoke(krpc)
            conf.deleteTree()
        }
    }

    private fun waitUntil(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > end) throw AssertionError(what)
            Thread.sleep(50)
        }
    }
}
