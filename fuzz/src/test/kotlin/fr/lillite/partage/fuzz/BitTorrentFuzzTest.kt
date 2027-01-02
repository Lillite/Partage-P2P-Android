package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.bittorrent.FullScrape
import fr.lillite.partage.bittorrent.i2p.DatagramLink
import fr.lillite.partage.bittorrent.i2p.I2pAddr
import fr.lillite.partage.bittorrent.i2p.I2pDht
import fr.lillite.partage.bittorrent.i2p.I2pUdpTracker
import fr.lillite.partage.bittorrent.i2p.SamUdpLink
import fr.lillite.partage.bittorrent.mutable.MutableLink
import fr.lillite.partage.bittorrent.social.FileRootCodec
import fr.lillite.partage.bittorrent.social.MiniBencode
import fr.lillite.partage.bittorrent.social.ReviewCodec
import fr.lillite.partage.bittorrent.social.TorrentListCodec
import fr.lillite.partage.bittorrent.vuze.VuzeCodec
import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.chat.ChatPayload
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncBloom
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncCrypto
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncNet
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncRoom
import fr.lillite.partage.bittorrent.vuze.chat.MsgSyncWire
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.InetSocketAddress

/** What strangers send around BitTorrent, outside libtorrent: the Vuze and I2P DHTs, rooms, reviews, trackers. */
class BitTorrentFuzzTest {
    @FuzzTest(maxDuration = "5m")
    fun vuzePackets(data: FuzzedDataProvider) {
        val bytes = data.grown()
        reads { VuzeCodec.decodeRequest(bytes, bytes.size) }
        reads { VuzeCodec.decodeReply(bytes, bytes.size) }
    }

    /** A room's readers, and the request of a node that knows the room (encrypted with its key). */
    @FuzzTest(maxDuration = "5m")
    fun vuzeRooms(data: FuzzedDataProvider) {
        val bytes = data.grown()
        timed {
            ChatPayload.decode(bytes)
            MsgSyncWire.decodeMap(bytes)?.let(MsgSyncBloom::fromMap)
        }
        reads { room.handle(contact, MsgSyncCrypto.encrypt(secret, bytes)) }
    }

    @FuzzTest(maxDuration = "5m")
    fun i2pDht(data: FuzzedDataProvider) {
        val dht = I2pDht(silent, OURS, 7001)
        val port = data.consumeInt()
        val bytes = data.grown()
        timed { SamUdpLink.parseSigned(bytes) }
        reads { dht.onRepliable(THEIRS, port, bytes) }
        reads { dht.onRaw(bytes) }
        reads { dht.import(bytes) }
        reads { I2pUdpTracker.parseAnnounce(bytes) }
    }

    @FuzzTest(maxDuration = "5m")
    fun reviewsAndLists(data: FuzzedDataProvider) {
        val bytes = data.grown()
        timed {
            ReviewCodec.decode(ByteArray(20), bytes, { _, _, _ -> true })
            TorrentListCodec.read(bytes)
            FileRootCodec.decode(bytes)
            MutableLink.parse(String(bytes, Charsets.UTF_8))
        }
        reads { MiniBencode.decode(bytes) }
    }

    @FuzzTest(maxDuration = "5m")
    fun trackerScrapes(data: FuzzedDataProvider) {
        val bytes = data.grown()
        reads { FullScrape.parse(ByteArrayInputStream(bytes), 1L shl 20) { } }
    }

    private companion object {
        val OURS = I2pAddr.encode64(ByteArray(387) { 1 })
        val THEIRS = I2pAddr.encode64(ByteArray(387) { 2 })
        val silent = object : DatagramLink {
            override fun sendRepliable(dest: String, toPort: Int, payload: ByteArray) = Unit
            override fun sendRaw(dest: String, toPort: Int, payload: ByteArray) = Unit
        }
        val contact = VuzeContact(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)), 6881), 55)
        val key = "salon".toByteArray()
        val secret = MsgSyncCrypto.generalSecret(key)
        val room by lazy {
            val net = object : MsgSyncNet {
                override val self = contact
                override fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray): ByteArray? = null
                override fun lookup(key: ByteArray): List<Pair<VuzeContact, ByteArray>> = emptyList()
                override fun register(key: ByteArray, value: ByteArray) = Unit
            }
            MsgSyncRoom(key, net, MsgSyncRoom.Identity.create())
        }
    }
}
