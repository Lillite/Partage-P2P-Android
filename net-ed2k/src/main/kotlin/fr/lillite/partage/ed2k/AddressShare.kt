package fr.lillite.partage.ed2k

import org.dkf.jed2k.Utils

/**
 * ED-96: what one Internet address may take from our upload queue. A user hash costs nothing to
 * make up: without this, one person with ten of them held ten places and every slot. As eMule
 * (CUploadQueue::AddClientToQueue), three clients at most wait at one address, so a family or the
 * users of one VPN server still fit; besides, they do not hold more than half of the slots
 * together while somebody else waits.
 */
internal object AddressShare {
    /** eMule's limit: clients of one address waiting or receiving at the same time. */
    const val MAX_CLIENTS = 3

    /** False for an address that says nothing of who is behind: unknown, this device (our own relays), the local network, a VPN's gateway. */
    fun counts(ip: Int): Boolean {
        if (ip == 0) return false
        val a = Utils.int2Address(ip) ?: return false
        return !(a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || sharedSpace(a.address))
    }

    /** 100.64.0.0/10: an operator's or a private network's inner addresses. */
    private fun sharedSpace(b: ByteArray) = b.size == 4 && b[0] == 100.toByte() && (b[1].toInt() and 0xC0) == 0x40

    /** True when [held] slots out of [slots] are enough for one address: half of them, one at least. */
    fun served(held: Int, slots: Int): Boolean = held >= (slots / 2).coerceAtLeast(1)
}
