package fr.lillite.partage.fuzz

import com.code_intelligence.jazzer.api.FuzzedDataProvider
import com.code_intelligence.jazzer.junit.FuzzTest
import fr.lillite.partage.ed2k.Aich
import fr.lillite.partage.ed2k.Captcha
import fr.lillite.partage.ed2k.Community
import fr.lillite.partage.ed2k.DirectCallbacks
import fr.lillite.partage.ed2k.Ed2kCollection
import fr.lillite.partage.ed2k.Ed2kTags
import fr.lillite.partage.ed2k.IpFilter
import fr.lillite.partage.ed2k.IrcClient
import fr.lillite.partage.ed2k.KadNote
import fr.lillite.partage.ed2k.ServerNatT
import fr.lillite.partage.ed2k.ServerOrigin
import fr.lillite.partage.ed2k.ServerSources
import fr.lillite.partage.ed2k.ServerUdp
import fr.lillite.partage.ed2k.ServerUdpListener
import fr.lillite.partage.ed2k.UtpEndpoint
import org.dkf.jed2k.crypt.UdpObfuscation
import org.dkf.jed2k.protocol.kad.KadSearchEntry
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/** What eMule servers, clients and Kad nodes send to the readers of net-ed2k, above jed2k's own. */
class EmuleFuzzTest {
    private val from = InetSocketAddress(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)), 4672)

    @FuzzTest(maxDuration = "5m")
    fun serverDatagrams(data: FuzzedDataProvider) {
        val bytes = data.grown()
        reads { udp.handle("s", ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)) }
        reads { Ed2kTags.read(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)) }
    }

    @FuzzTest(maxDuration = "5m")
    fun sharedFiles(data: FuzzedDataProvider) {
        val bytes = data.grown()
        timed { community.parseSharedList(bytes) }
    }

    @FuzzTest(maxDuration = "5m")
    fun natTraversal(data: FuzzedDataProvider) {
        val bytes = data.consumeRemainingAsBytes()
        timed {
            ServerNatT.parseInfo(bytes)
            ServerNatT.parseWake(bytes)
            DirectCallbacks({ true }).read(bytes, from)
        }
    }

    /** Several packets on one endpoint: a connection is opened, fed and closed by the other side. */
    @FuzzTest(maxDuration = "5m")
    fun utpPackets(data: FuzzedDataProvider) {
        val utp = UtpEndpoint({ _, _ -> }, { { } })
        timed {
            var left = 64
            while (data.remainingBytes() > 0 && left-- > 0) utp.onPacket(from, data.consumeBytes(data.consumeInt(0, 200)))
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun obfuscation(data: FuzzedDataProvider) {
        val key = data.consumeInt()
        val bytes = data.consumeRemainingAsBytes()
        timed {
            UdpObfuscation.decryptClient(bytes, bytes.size, ByteArray(16), byteArrayOf(8, 8, 8, 8))
            UdpObfuscation.decryptKadKeys(bytes, bytes.size, ByteArray(16))
            UdpObfuscation.decryptKadVerifyKeyKeys(bytes, bytes.size, key)
            UdpObfuscation.decryptFromServer(bytes, bytes.size, key)
        }
    }

    @FuzzTest(maxDuration = "5m")
    fun recoveryData(data: FuzzedDataProvider) {
        val size = data.consumeLong(0, 1L shl 38)
        val part = data.consumeInt()
        val bytes = data.grown()
        timed { Aich.verifyRecovery(size, ByteArray(20), part, ByteBuffer.wrap(bytes)) }
    }

    @FuzzTest(maxDuration = "5m")
    fun notesAndCaptchas(data: FuzzedDataProvider) {
        val bytes = data.grown()
        timed { Captcha.acceptable(bytes) }
        reads { KadNote.of(KadSearchEntry().also { it.get(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)) }) }
    }

    @FuzzTest(maxDuration = "5m")
    fun ircLines(data: FuzzedDataProvider) {
        val lines = data.grownText().lineSequence().take(MAX_LINES).toList()
        val irc = IrcClient()
        reads { lines.forEach(irc::handle) }
    }

    @FuzzTest(maxDuration = "5m")
    fun serverLists(data: FuzzedDataProvider) {
        val bytes = data.grown()
        val text = String(bytes, Charsets.UTF_8)
        reads { ServerSources.read(bytes, ServerOrigin.USER) }
        reads { ServerSources.readJson(text, ServerOrigin.USER) }
        reads { ServerSources.readText(text, ServerOrigin.USER) }
    }

    @FuzzTest(maxDuration = "5m")
    fun collectionsAndFilters(data: FuzzedDataProvider) {
        val bytes = data.grown()
        reads { Ed2kCollection.parse(bytes) }
        reads { IpFilter.parse(bytes, 127) }
    }

    private companion object {
        const val MAX_LINES = 500
        val udp by lazy { ServerUdp(0, object : ServerUdpListener {}, bind = InetAddress.getLoopbackAddress()) }
        val community by lazy {
            Community(Files.createTempDirectory("essai-emule").toFile().apply { deleteOnExit() }, { emptyList() }, { null }, { 0 }, { 0 })
        }
    }
}
