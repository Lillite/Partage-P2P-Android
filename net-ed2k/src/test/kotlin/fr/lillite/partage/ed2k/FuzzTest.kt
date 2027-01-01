package fr.lillite.partage.ed2k

import fr.lillite.partage.core.net.Stun
import org.dkf.jed2k.exception.JED2KException
import org.dkf.jed2k.protocol.PacketHeader
import org.dkf.jed2k.protocol.PacketKey
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

/**
 * NF-08: no malformed input may crash the engine. Every packet the eD2k (server, client) and
 * Kad decoders know is fed random and truncated payloads, and every file reader random bytes
 * and damaged real files. A decoding error is expected (the engine then closes the link or
 * drops the datagram); an Error (memory, stack) or a slow decode is a bug.
 */
class FuzzTest {
    private val random = Random(20261209)

    private fun keysOf(combiner: Class<*>, field: String): Set<PacketKey> {
        val f = combiner.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return (f.get(null) as Map<PacketKey, *>).keys
    }

    private fun payloads(): Sequence<ByteArray> = sequence {
        yield(ByteArray(0))
        for (size in listOf(1, 2, 4, 7, 16, 17, 33, 64, 255, 1_024, 10_000)) {
            repeat(6) { yield(ByteArray(size).also(random::nextBytes)) }
            // Plausible prefixes (counts and lengths of 0xFF…): huge declared sizes
            yield(ByteArray(size) { 0xFF.toByte() })
            yield(ByteArray(size) { if (it % 4 == 0) 0x7F else 0 })
        }
    }

    /** Packets: only what Connection and DhtTracker catch; files: any Exception (their callers use runCatching). */
    private fun check(what: String, files: Boolean = false, block: () -> Unit) {
        val t0 = System.nanoTime()
        try {
            block()
        } catch (_: JED2KException) {
        } catch (_: RuntimeException) {
        } catch (e: java.io.IOException) {
        } catch (e: Exception) {
            if (!files) fail("$what : ${e.javaClass.simpleName} ${e.message}")
        } catch (e: Throwable) {
            fail("$what : ${e.javaClass.simpleName} ${e.message}")
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        if (ms > 2_000) fail("$what : décodage trop lent ($ms ms)")
    }

    private fun fuzzCombiner(combiner: org.dkf.jed2k.protocol.PacketCombiner, keys: Set<PacketKey>) {
        for (k in keys) for (p in payloads()) {
            check("paquet ${"%02X".format(k.protocol)}/${"%02X".format(k.packet)} de ${p.size} octets") {
                val h = PacketHeader().apply { reset(k, p.size + 1) } // the size counts the opcode
                val b = ByteBuffer.wrap(p.copyOf(combiner.serviceSize(h))).order(ByteOrder.LITTLE_ENDIAN)
                combiner.unpack(h, b)
            }
        }
    }

    @Test fun serverPackets() = fuzzCombiner(org.dkf.jed2k.protocol.server.PacketCombiner(),
        keysOf(org.dkf.jed2k.protocol.server.PacketCombiner::class.java, "supportedPacketsServer"))

    @Test fun clientPackets() = fuzzCombiner(org.dkf.jed2k.protocol.client.PacketCombiner(),
        keysOf(org.dkf.jed2k.protocol.client.PacketCombiner::class.java, "supportedPacketsClient"))

    @Test fun kadPackets() = fuzzCombiner(org.dkf.jed2k.protocol.kad.PacketCombiner(),
        keysOf(org.dkf.jed2k.protocol.kad.PacketCombiner::class.java, "supportedPacketsKad"))

    /** Real files damaged byte by byte, cut short, and plain noise. */
    private fun damaged(valid: ByteArray): Sequence<ByteArray> = sequence {
        for (p in payloads()) yield(p)
        for (cut in listOf(1, 2, 5, 10, valid.size / 2, valid.size - 1)) if (cut in 0..valid.size) yield(valid.copyOf(cut))
        repeat(200) {
            val b = valid.copyOf()
            repeat(1 + random.nextInt(4)) { if (b.isNotEmpty()) b[random.nextInt(b.size)] = random.nextInt(256).toByte() }
            yield(b)
        }
    }

    @Test fun fileReaders() {
        val known = KnownMet.write(listOf(KnownFile("/x/a.bin", "a.bin", 20_000_000, 1, ByteArray(16) { 1 },
            List(3) { ByteArray(16) { 2 } }, ByteArray(20) { 3 })))
        for (b in damaged(known)) check("known.met", files = true) { KnownMet.read(b) }
        val servers = ServerMet.write(listOf(ServerEntry("s", "10.0.0.1", 4661)))
        for (b in damaged(servers)) check("server.met", files = true) { ServerMet.read(b, ServerOrigin.USER) }
        for (b in damaged(ByteArray(64) { it.toByte() })) {
            check("clients.met", files = true) { Credits.read(b) }
            check(".part.met", files = true) { PartMet.parse(b) }
            check(".emulecollection", files = true) { Ed2kCollection.parse(b) }
            check("ipfilter", files = true) { IpFilter.parse(b, 127) }
            check("préférences", files = true) { ConfigImport.settings(ConfigImport.parseIni(String(b, Charsets.ISO_8859_1))) }
            check("cryptkey.dat", files = true) { RsaKey.fromCryptKeyDat(b) }
        }
    }

    /** NAT traversal: whatever a peer sends on an open UDP stream, memory stays bounded and nothing throws. */
    @Test fun natTraversalFrames() {
        val nat = NatTraversal(null, 0, ByteArray(16), { emptyList() }, {}) // never started: nothing leaves
        val types = byteArrayOf(NatTraversal.PUNCH_ACK, NatTraversal.DATA, NatTraversal.ACK, NatTraversal.FIN, NatTraversal.KEEP, 0, 0x7F, -1)
        repeat(20) { round ->
            val s = UdpStream(nat, java.net.InetSocketAddress("192.0.2.1", 4662), round, initiator = round % 2 == 0)
            for (t in types) for (p in payloads()) {
                check("NAT-T type $t, ${p.size} octets") { s.onPacket(t, p) }
                // sequence numbers near the window and far away (wrap-around)
                val seq = ByteBuffer.allocate(4 + p.size.coerceAtMost(1_400)).putInt(random.nextInt(130) - 2).put(p, 0, p.size.coerceAtMost(1_400)).array()
                check("NAT-T données en désordre") { s.onPacket(NatTraversal.DATA, seq) }
            }
            check("NAT-T tick") { s.tick(System.currentTimeMillis() + random.nextInt(120_000)) }
            runCatching { s.close() }
        }
    }

    /** Partage P2P's own frames heard from anyone: Wi-Fi announces, STUN answers, directory profiles from Kad. */
    @Test fun partageFrames() {
        val tx = ByteArray(12).also(random::nextBytes)
        for (p in payloads()) {
            check("annonce Wi-Fi de ${p.size} octets") { LanCast.parse(p)?.let { (h, port) -> if (h.size != 16 || port !in 1..65535) fail("annonce") } }
            val lan = "PPLAN".toByteArray() + byteArrayOf(1) + p
            check("annonce Wi-Fi valide en tête") { LanCast.parse(lan) }
            check("STUN de ${p.size} octets") { Stun.parse(p, p.size, tx) }
            // a STUN success header for our transaction, then random attributes
            val stun = ByteBuffer.allocate(20 + p.size).putShort(0x0101).putShort(p.size.toShort()).putInt(0x2112A442).put(tx).put(p).array()
            check("STUN réponse de ${p.size} octets") { Stun.parse(stun, stun.size, tx) }
            check("fiches d'annuaire de ${p.size} octets") {
                val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
                val entries = ArrayList<org.dkf.jed2k.protocol.kad.KadSearchEntry>()
                while (b.hasRemaining() && entries.size < 50) {
                    val e = org.dkf.jed2k.protocol.kad.KadSearchEntry()
                    try { e.get(b) } catch (_: Exception) { break }
                    entries += e
                }
                Directory.parse(entries).forEach { if (it.port !in 1..65535) fail("port ${it.port}") }
            }
        }
    }
}
