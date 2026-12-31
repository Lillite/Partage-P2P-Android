package fr.lillite.partage.bittorrent

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * VT-M3: a UDP link to [target] on this machine that loses [lossPerThousand] packets and delays the others by [delayMs]
 * each way, for uTP. The same ranks are lost at every run.
 */
class RelaisUdp(private val target: Int, private val lossPerThousand: Int, private val delayMs: Long) : AutoCloseable {
    private val local = InetAddress.getLoopbackAddress()
    private val near = DatagramSocket(0, local).apply { receiveBufferSize = BUFFER }
    private val far = DatagramSocket(0, local).apply { receiveBufferSize = BUFFER }
    private val clock = Executors.newSingleThreadScheduledExecutor()

    @Volatile private var caller: SocketAddress? = null

    /** Bytes that went through so far: tells whether the two sides found another way. */
    val relayed = java.util.concurrent.atomic.AtomicLong()

    /** Where the engine must call instead of [target]. */
    val port: Int get() = near.localPort

    init {
        relay(near, 1) { p ->
            caller = p.socketAddress
            DatagramPacket(p.data, p.length, local, target) to far
        }
        relay(far, 2) { p -> caller?.let { DatagramPacket(p.data, p.length, it) to near } }
    }

    private fun relay(from: DatagramSocket, seed: Int, route: (DatagramPacket) -> Pair<DatagramPacket, DatagramSocket>?) {
        val chance = Random(seed)
        Thread {
            runCatching {
                while (true) {
                    val p = DatagramPacket(ByteArray(2048), 2048)
                    from.receive(p)
                    val (packet, by) = route(p) ?: continue
                    relayed.addAndGet(p.length.toLong())
                    if (chance.nextInt(1000) >= lossPerThousand) clock.schedule({ runCatching { by.send(packet) } }, delayMs, TimeUnit.MILLISECONDS)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    override fun close() {
        near.close()
        far.close()
        clock.shutdownNow()
    }

    private companion object {
        const val BUFFER = 4 shl 20
    }
}
