package org.dkf.jed2k;

/**
 * eMule client-to-client extensions handled by the application (secure identification,
 * AICH answers…). Set on Session.clientExtension; every call happens on the session thread.
 */
public interface ClientExtension {
    /** Secure identification level we announce in the Hello (eMule: 3 = v1 and v2, 0 = none). */
    default int secureIdentLevel() { return 0; }

    /**
     * The AICH root of [md4] we may put in our file identifier: only one we trust without a vote
     * (from the link). A wrong root makes eMule take it for another file. Null when none.
     */
    default byte[] aichRootFor(org.dkf.jed2k.protocol.Hash md4) { return null; }

    /** Hello exchange done (either direction), before any file request is sent. */
    default void onHelloDone(PeerConnection c) {}

    /** A packet jed2k does not parse; [payload] is the packet body after the opcode. */
    default void onPacket(PeerConnection c, byte protocol, byte opcode, byte[] payload) {}

    default void onDisconnect(PeerConnection c) {}

    /** AICH version we announce in the Hello (1 = we answer AICH requests). */
    default int aichVersion() { return 0; }

    /** Our own Hello tags (Partage P2P extensions: string names, ignored by other clients). */
    default java.util.List<org.dkf.jed2k.protocol.tag.Tag> extraHelloTags() { return java.util.Collections.emptyList(); }

    /**
     * Our own Hello tags for this connection. When answering, [c].remote() holds the other
     * side's Hello; when we speak first it is still empty.
     */
    default java.util.List<org.dkf.jed2k.protocol.tag.Tag> extraHelloTags(PeerConnection c) { return extraHelloTags(); }

    /**
     * A Kad source of [t]; [extra] holds its string-named tags (our extensions). Return true
     * when the application reaches it itself (IPv6, NAT traversal): jed2k then skips it.
     * [sourceType] is eMule's (1/4 open, 3/5 firewalled with buddy, 6 direct callback).
     */
    default boolean onKadSource(Transfer t, org.dkf.jed2k.protocol.Hash userHash, int ip, int tcpPort, int udpPort, int sourceType,
                                org.dkf.jed2k.protocol.Endpoint buddy, org.dkf.jed2k.protocol.kad.KadId buddyId,
                                java.util.Map<String, org.dkf.jed2k.protocol.tag.Tag> extra) { return false; }

    /**
     * A firewalled Kad source with a buddy (types 3 and 5), before jed2k asks the buddy for a
     * callback. [cryptOptions] is its TAG_ENCRYPTION (eMuleAI sets 0x80 for uTP NAT traversal).
     * Return true when the application reaches it itself (eMuleAI rendezvous): jed2k skips it.
     */
    default boolean onFirewalledKadSource(Transfer t, org.dkf.jed2k.protocol.Hash userHash, int ip, int tcpPort, int udpPort,
                                          org.dkf.jed2k.protocol.Endpoint buddy, org.dkf.jed2k.protocol.kad.KadId buddyId,
                                          int cryptOptions) { return false; }

    /**
     * TM-10: a firewalled Kad source whose UDP port is open (type 6), before jed2k asks it to
     * connect to us (OP_DIRECTCALLBACKREQ). Return true when the application reaches it itself.
     */
    default boolean onDirectKadSource(Transfer t, org.dkf.jed2k.protocol.Hash userHash, int ip, int udpPort, int cryptOptions) { return false; }

    /**
     * A downloaded piece failed its MD4 check. Return true to take over (AICH): the data stays
     * on disk until {@link Transfer#repairPiece} or {@link Transfer#restorePieceFully} is called.
     * [writers] tells who sent each block (null where unknown).
     */
    default boolean onPieceCorrupted(Transfer t, int pieceIndex, org.dkf.jed2k.protocol.Endpoint[] writers) { return false; }
}
