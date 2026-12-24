package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.tribler.ContentDiscovery
import fr.lillite.partage.tribler.Discovery
import fr.lillite.partage.tribler.HealthItems
import fr.lillite.partage.tribler.Ipv8Node
import fr.lillite.partage.tribler.Ipv8PrivateKey
import fr.lillite.partage.tribler.Lz4Frame
import fr.lillite.partage.tribler.Packets
import fr.lillite.partage.tribler.TorrentMetadata
import fr.lillite.partage.tribler.TriblerStore
import fr.lillite.partage.tribler.WireException
import fr.lillite.partage.tribler.WireReader
import java.net.InetSocketAddress

/**
 * LH-24: what Tribler peers send is read by these; nothing they send may crash the node, loop, or
 * unpack beyond [Lz4Frame.MAX_OUTPUT]. Only [WireException] (a refused packet) is allowed out.
 */
class TriblerFuzzTest {
    @FuzzTest(maxDuration = "5m")
    fun lz4(data: FuzzedDataProvider) {
        try {
            val d = Lz4Frame.decode(data.consumeRemainingAsBytes())
            check(d.data.size <= Lz4Frame.MAX_OUTPUT)
        } catch (_: WireException) {
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun metadataAndHealth(data: FuzzedDataProvider) {
        val bytes = data.consumeRemainingAsBytes()
        try {
            TorrentMetadata.readAll(bytes).forEach {
                it.valid()
                it.magnet()
            }
        } catch (_: WireException) {
        }
        try {
            HealthItems.read(bytes, 0).forEach { check(it.first >= 0 && it.second >= 0) }
        } catch (_: WireException) {
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun discoveryMessages(data: FuzzedDataProvider) {
        val newStyle = data.consumeBoolean()
        val kind = data.consumeInt(0, 2)
        val r = WireReader(data.consumeRemainingAsBytes())
        try {
            when (kind) {
                0 -> Discovery.readIntroRequest(r, newStyle)
                1 -> Discovery.readIntroResponse(r, newStyle)
                else -> Discovery.readPunctureRequest(r, newStyle)
            }
        } catch (_: WireException) {
        }
    }

    /** Whole signed messages, as a peer would send them, into a community that never sends. */
    @FuzzTest(maxDuration = "5m")
    fun contentDiscovery(data: FuzzedDataProvider) {
        val id = data.pickValue(intArrayOf(3, 4, 101, 102, 201, 202, 245, 246, 231, 232, 233, 234, 249, 250, data.consumeInt(0, 255)))
        val body = data.consumeRemainingAsBytes()
        val packet = if (id == Discovery.PUNCTURE_REQUEST || id == Discovery.NEW_PUNCTURE_REQUEST) {
            Packets.unsigned(PREFIX, id, body)
        } else {
            Packets.signed(PREFIX, id, PEER, body)
        }
        community.onPacket(FROM, packet)
    }

    private companion object {
        val PEER: Ipv8PrivateKey = Ipv8PrivateKey.generate()
        val PREFIX: ByteArray = Packets.prefix(ContentDiscovery.COMMUNITY_ID)
        val FROM = InetSocketAddress("192.0.2.1", 7759)

        // a node never started: every send returns false, nothing leaves the machine
        val community = ContentDiscovery(Ipv8Node(Ipv8PrivateKey.generate()), TriblerStore(1_000), bootstrap = { emptyList() })
    }
}
