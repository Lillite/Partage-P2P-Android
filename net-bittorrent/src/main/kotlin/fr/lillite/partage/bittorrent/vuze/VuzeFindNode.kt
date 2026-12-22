package fr.lillite.partage.bittorrent.vuze

// The FIND_NODE reply body (DHTUDPPacketReplyFindNode), out of VuzeCodec to keep it small.

internal fun VuzeOut.findNode(a: VuzeAnswer.FindNode) {
    if (version >= VuzeWire.V_ANTI_SPOOF) out.writeInt(a.randomId)
    if (version >= VuzeWire.V_XFER_STATUS) out.writeInt(a.status)
    if (version >= VuzeWire.V_SIZE_ESTIMATE) out.writeInt(a.size)
    if (version >= VuzeWire.V_VIVALDI) noPositions()
    contacts(a.contacts)
}

internal fun VuzeIn.findNode(): VuzeAnswer.FindNode {
    val random = if (version >= VuzeWire.V_ANTI_SPOOF) input.readInt() else 0
    val status = if (version >= VuzeWire.V_XFER_STATUS) input.readInt() else 0
    val size = if (version >= VuzeWire.V_SIZE_ESTIMATE) input.readInt() else 0
    if (version >= VuzeWire.V_VIVALDI) skipPositions()
    return VuzeAnswer.FindNode(random, contacts(), status, size)
}
