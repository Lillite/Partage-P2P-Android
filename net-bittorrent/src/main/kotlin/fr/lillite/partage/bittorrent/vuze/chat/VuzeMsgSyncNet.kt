package fr.lillite.partage.bittorrent.vuze.chat

import fr.lillite.partage.bittorrent.vuze.VuzeContact
import fr.lillite.partage.bittorrent.vuze.VuzeDht
import fr.lillite.partage.bittorrent.vuze.VuzeTransfer
import fr.lillite.partage.bittorrent.vuze.VuzeWire

/** LF-18: a room's network on our Vuze DHT node: calls by [VuzeTransfer], entries by [VuzeDht]. */
class VuzeMsgSyncNet(private val dht: VuzeDht, private val transfer: VuzeTransfer) : MsgSyncNet {
    override val self: VuzeContact get() = VuzeContact(dht.node.external, VuzeWire.VERSION)

    override fun call(to: VuzeContact, transferKey: ByteArray, data: ByteArray): ByteArray? = transfer.call(to, transferKey, data)

    override fun lookup(key: ByteArray): List<Pair<VuzeContact, ByteArray>> =
        dht.entries(key).filter { it.originator.address != dht.node.external }.map { it.originator to it.bytes }

    // FLAG_SINGLE_VALUE (0): one value per writer, as MsgSyncHandler writes it
    override fun register(key: ByteArray, value: ByteArray) {
        dht.announce(key, value, 0)
    }
}
