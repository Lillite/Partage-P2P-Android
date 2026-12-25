package fr.lillite.partage.bittorrent.vuze

import java.util.concurrent.CompletableFuture

/**
 * LF-19: what [VuzeLookup], [VuzeDht] and [VuzeTransfer] need of a Vuze DHT node, whatever carries
 * its packets: [VuzeNode] over UDP (the public DHT), [fr.lillite.partage.bittorrent.vuze.i2p.VuzeI2pNode]
 * over I2P datagrams (BiglyBT's anonymous DHT, as its I2P plugin speaks it).
 */
interface VuzeNet {
    /** Our contact as the others see it. */
    val self: VuzeContact

    val id: ByteArray get() = self.id
    val table: VuzeTable
    val store: VuzeStore

    /** How long a request waits for its reply. */
    val timeoutMs: Long

    /** The most data one DATA packet carries: a UDP packet's worth, more on I2P (DHTTransportAZ.MAX_DATA_SIZE). */
    val maxData: Int get() = VuzeWire.MAX_DATA

    /** LF-18: where the DATA packets go ([VuzeTransfer]). Called on the reading thread: never blocks. */
    var onData: ((VuzeAsk.Data, VuzeContact, Long) -> Unit)?

    fun now(): Long

    /** Whether [c] may be asked anything from here. */
    fun reachable(c: VuzeContact): Boolean

    /** Sends [ask] to [to]; the reply, or null after [timeoutMs]. */
    fun ask(to: VuzeContact, ask: VuzeAsk, timeoutMs: Long = this.timeoutMs): CompletableFuture<VuzeReply?>

    /** A DATA packet, which no reply packet answers; false when it could not leave. */
    fun sendData(to: VuzeContact, connection: Long, data: VuzeAsk.Data): Boolean

    fun newConnection(): Long
}
