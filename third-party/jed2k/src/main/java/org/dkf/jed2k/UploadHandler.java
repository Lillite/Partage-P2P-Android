package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Hash;

/**
 * The upload side of the client: what we share, the waiting queue, the slots and the
 * data we send. jed2k only downloads; the application plugs this in (Session.uploadHandler).
 * Every call happens on the session thread.
 */
public interface UploadHandler {
    /** OP_REQUESTFILENAME: answer with the name if we share it; false = not shared. */
    boolean onFileRequest(PeerConnection c, Hash hash);
    /** OP_SETREQFILEID: answer with the parts we have; false = not shared. */
    boolean onFileStatusRequest(PeerConnection c, Hash hash);
    /** OP_HASHSETREQUEST: answer with the part hashes; false = unknown. */
    boolean onHashSetRequest(PeerConnection c, Hash hash);
    /**
     * OP_MULTIPACKET_EXT2 (eMule 0.50 file identifiers): answer with OP_MULTIPACKETANSWER_EXT2
     * (c.sendPacket), then whatever follows a name or a status (comments, ICS), if we share the
     * file and the identifier matches ours; false = not shared or another file (the connection
     * then answers OP_FILEREQANSNOFIL). The source request inside is handled by the connection.
     */
    default boolean onMultiPacketExt2(PeerConnection c, org.dkf.jed2k.protocol.client.MultiPacketExt2 m) { return false; }
    /** OP_HASHSETREQUEST2: answer with OP_HASHSETANSWER2 (c.sendPacket); false = not answered (nothing is sent). */
    default boolean onHashSetRequest2(PeerConnection c, org.dkf.jed2k.protocol.client.HashSetRequest2 r) { return false; }
    /** OP_STARTUPLOADREQ: queue the client or give it a slot. [hash] may be null (old clients). */
    void onStartUpload(PeerConnection c, Hash hash);
    /** OP_REQUESTPARTS: up to three ranges [begin, end) of the file. */
    void onRequestParts(PeerConnection c, Hash hash, long[] begin, long[] end);
    /** OP_CANCELTRANSFER or OP_END_OF_DOWNLOAD: the client stops downloading from us. */
    void onCancel(PeerConnection c);
    /** Hello exchange finished (either direction): the remote user hash is known. */
    void onHandshake(PeerConnection c);
    void onDisconnect(PeerConnection c);
    /** Everything queued on [c] went out to the socket: room to send more data now. */
    default void onDrained(PeerConnection c) {}
    /** OP_REASKFILEPING from a client in our queue (UDP); answer with OP_REASKACK and its rank. */
    /**
     * Clients downloading a complete shared file [hash] from us (in a slot or in the queue), for
     * the source exchange: eMule answers with them for its complete files.
     */
    default java.util.List<Transfer.SourceRecord> sourcesFor(org.dkf.jed2k.protocol.Hash hash, PeerConnection requester) {
        return java.util.Collections.emptyList();
    }

    default void onUdpReask(Session s, java.net.InetSocketAddress from, byte[] payload) {}
    /** A source exchange request came far sooner than eMule ever sends one (Anti-XS). */
    default void onSxTooSoon(PeerConnection c) {}
    /** The same, with the file it was about: a client asks once per file on each new connection. */
    default void onSxTooSoon(PeerConnection c, org.dkf.jed2k.protocol.Hash file) { onSxTooSoon(c); }
    /** About once a second: slots, queue upkeep, sending within the rate limit. */
    void secondTick(Session s, long now);
}
