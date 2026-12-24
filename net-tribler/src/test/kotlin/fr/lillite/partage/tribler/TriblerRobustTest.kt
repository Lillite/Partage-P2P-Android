package fr.lillite.partage.tribler

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetSocketAddress
import kotlin.random.Random

/** LH-24: random signed messages of every kind never break the community (only refused). */
class TriblerRobustTest {
    @Test fun randomMessagesAreRefusedNotCrashing() {
        val rnd = Random(20261224)
        val peer = Ipv8PrivateKey.generate()
        val prefix = Packets.prefix(ContentDiscovery.COMMUNITY_ID)
        val store = TriblerStore(100)
        val community = ContentDiscovery(Ipv8Node(Ipv8PrivateKey.generate()), store, bootstrap = { emptyList() })
        val ids = intArrayOf(3, 4, 101, 102, 201, 202, 245, 246, 231, 232, 233, 234, 249, 250)
        val from = InetSocketAddress("192.0.2.1", 7759)
        // seeds that reach deep: a real answer, a real query, a real health
        val seeds = listOf(
            WireWriter().u32(1).bytes(Lz4Frame.encode(TorrentMetadata.unsignedOf(ByteArray(20) { 1 }, 1, "a", "", 0).serialized())).toByteArray(),
            WireWriter().u32(1).varlenH("""{"txt_filter":"\"a\"","first":1,"last":50,"hide_xxx":true}""".toByteArray()).toByteArray(),
            WireWriter().u8(2).u8(1).bytes(ByteArray(20)).u32(1).u32(1).u64(1).utf8H("udp://x").toByteArray(),
        )
        var refused = 0
        repeat(20_000) { i ->
            val id = ids[rnd.nextInt(ids.size)]
            val body = if (i % 3 == 0) {
                seeds[rnd.nextInt(seeds.size)].copyOf().also { b -> repeat(rnd.nextInt(1, 4)) { if (b.isNotEmpty()) b[rnd.nextInt(b.size)] = rnd.nextInt(256).toByte() } }
                    .let { it.copyOf(rnd.nextInt(it.size + 1)) }
            } else {
                rnd.nextBytes(rnd.nextInt(0, 400))
            }
            val packet = if (id == Discovery.PUNCTURE_REQUEST || id == Discovery.NEW_PUNCTURE_REQUEST) Packets.unsigned(prefix, id, body) else Packets.signed(prefix, id, peer, body)
            try {
                community.onPacket(from, packet)
            } catch (_: WireException) {
                refused++
            }
        }
        // nothing sent (node not started) and nothing kept beyond the store's bound
        assertEquals(true, store.size() <= 100)
        assertEquals(true, refused > 0)
    }
}
