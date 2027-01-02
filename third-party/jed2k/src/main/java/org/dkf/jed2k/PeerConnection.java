package org.dkf.jed2k;

import org.dkf.jed2k.data.PeerRequest;
import org.dkf.jed2k.data.PieceBlock;
import org.dkf.jed2k.data.Region;
import org.dkf.jed2k.disk.AsyncWrite;
import org.dkf.jed2k.disk.AsyncWritePart;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.BitField;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.PacketCombiner;
import org.dkf.jed2k.protocol.client.*;
import org.dkf.jed2k.protocol.server.*;
import org.dkf.jed2k.protocol.server.search.SearchResult;
import org.dkf.jed2k.protocol.tag.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.SocketChannel;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import static org.dkf.jed2k.protocol.tag.Tag.tag;

import org.dkf.jed2k.protocol.PacketCombiner;

/*
Usual packets order in case of we establish connection to remote peer
                                         remote peer
+                                          +
|       Hello                              |
+------------------------------------------>
|       HelloAnswer                        |
<------------------------------------------+
|       ExtHello(opt)                      |
+------------------------------------------>
|       ExtHelloAnswer(opt)                |
<------------------------------------------+
|       FileRequest                        |
+------------------------------------------>
|       FileAnswer                         |
<------------------------------------------+
|       FileStatusRequest                  |
+------------------------------------------>
|       FileStatusAnswer/NoFileStatus      |
<------------------------------------------+
|       HashSetRequest(file dataSize > 9M)     |
+------------------------------------------>
|       HashSetAnswer                      |
<------------------------------------------+
|       RequestParts32/64                  |
+------------------------------------------>
|       SendingParts32/64 or OutOfParts    |
<------------------------------------------+
|                                          |
+                                          +

For incoming connection we have different order in first two packets
                                         remote peer
+                                          +
|       Hello                              |
<------------------------------------------+
|       HelloAnswer                        |
+------------------------------------------>
|       ExtHello(opt)                      |
<------------------------------------------+
|       ExtHelloAnswer(opt)                |
+------------------------------------------>
|       FileRequest for LowID source       |
+------------------------------------------>

*/
public class PeerConnection extends Connection {

    public static final int MAX_OUTGOING_BUFFER_SIZE = 102*2 + 8; // look at PeerConnectionTest for details

    /**
     * peer connection speed over transfer's average speed
     */
    public enum PeerSpeed {
        SLOW,
        MEDIUM,
        FAST
    }

    private class PendingBlock {
        public PieceBlock block;
        // the picker's piece this block was requested from: a part restored for AICH repair
        // gets a new one, and a request made before must not touch it (#152)
        DownloadingPiece piece;
        long dataSize;
        long createTime;
        Region dataLeft;
        ByteBuffer buffer;
        /** Offsets in the file: start of the block, first byte asked for, end of the block. */
        final long blockBegin, begin, end;
        /** Offset in the file of the first byte the buffer holds: those before are in the file (VT-E5, VT-E22). */
        long from;
        /** Its data comes compressed: useless before it is whole. */
        boolean compressed = false;
        int packedSize = 0;

        /**
         * class for handle downloading block data
         * @param b requested piece block
         * @param totalSize dataSize of transfer
         * @param saved bytes at its start we already have
         */
        public PendingBlock(PieceBlock b, long totalSize, int saved) {
            assert totalSize > 0;
            block = b;
            this.dataSize = b.size(totalSize);
            buffer = null;
            createTime = Time.currentTime();
            org.dkf.jed2k.data.Range r = b.range(totalSize);
            blockBegin = r.left;
            end = r.right;
            begin = blockBegin + saved;
            from = begin;
            dataLeft = new Region(range());
        }

        org.dkf.jed2k.data.Range range() { return org.dkf.jed2k.data.Range.make(begin, end); }

        /** Place of its first byte in the buffer. */
        int fromInBlock() { return (int) (from - blockBegin); }

        /** Forgets compressed data that was not this block's. */
        void startAgain() {
            compressed = false;
            dataLeft = new Region(range());
        }

        public boolean isCompleted() {
            return dataLeft.empty();
        }

        int compareTo(PieceBlock b) {
            return block.compareTo(b);
        }

        @Override
        public String toString() {
            return String.format("%s dataSize %d", block, dataSize);
        }
    }

    private static Logger log = LoggerFactory.getLogger(PeerConnection.class);

    private RemotePeerInfo remotePeerInfo = new RemotePeerInfo();

    /**
     * peer connection's transfer
     * null for incoming connections before attach to transfer
     */
    private Transfer transfer = null;

    /**
     * pieces available in remote endpoint
     * null before we get packet with file status answer
     */
    private BitField remotePieces = null;

    /**
     * calculated peer speed
     */
    private PeerSpeed speed = PeerSpeed.SLOW;

    /**
     * record in policy for this peer connection
     */
    private Peer peerInfo;

    private boolean failed = false;

    /**
     * channel transferring data
     * peer request header has been read and we awaiting or already reading payload data
     */
    private boolean transferringData = false;

    /**
     * current peer request from remote peer
     * next will be payload data
     */
    private PeerRequest recvReq = null;

    /**
     * special flag if current peer request is compressed
     */
    private boolean recvReqCompressed = false;

    /**
     * the current data goes nowhere, although its block is one we wait for
     */
    private boolean skipping = false;

    /**
     * offset in current peer request
     */
    private int recvPos = 0;

    private LinkedList<PendingBlock> downloadQueue = new LinkedList<PendingBlock>();

    /**
     * network endpoint for outgoing connections
     */
    private Endpoint endpoint;


    PeerConnection(Endpoint point,
            ByteBuffer incomingBuffer,
            ByteBuffer outgoingBuffer,
            PacketCombiner packetCombiner,
            Session session,
            Transfer transfer, Peer peerInfo) throws IOException {
        super(incomingBuffer, outgoingBuffer, packetCombiner, session);
        this.transfer = transfer;
        endpoint = point;
        this.peerInfo = peerInfo;
    }

    PeerConnection(ByteBuffer incomingBuffer,
            ByteBuffer outgoingBuffer,
            PacketCombiner packetCombiner,
            Session session,
            SocketChannel socket) throws IOException {
        super(incomingBuffer, outgoingBuffer, packetCombiner, session, socket);
        endpoint = new Endpoint();
        peerInfo = null;
    }

    public static PeerConnection make(SocketChannel socket, Session session) throws JED2KException {
        try {
            ByteBuffer ibuff = ByteBuffer.allocate(8128);
            ByteBuffer obuff = ByteBuffer.allocate(MAX_OUTGOING_BUFFER_SIZE);
            return  new PeerConnection(ibuff, obuff, new org.dkf.jed2k.protocol.client.PacketCombiner(), session, socket);
        } catch(ClosedChannelException e) {
            throw new JED2KException(ErrorCode.CHANNEL_CLOSED);
        } catch(IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        } catch(OutOfMemoryError e) {
            throw new JED2KException(ErrorCode.NO_MEMORY);
        } catch(Exception e) {
            throw new JED2KException(ErrorCode.INTERNAL_ERROR);
        }
    }

    public static PeerConnection make(Session ses, final Endpoint point, Transfer transfer, Peer peerInfo) throws JED2KException {
        try {
            ByteBuffer ibuff = ByteBuffer.allocate(8128);
            ByteBuffer obuff = ByteBuffer.allocate(MAX_OUTGOING_BUFFER_SIZE);
            return new PeerConnection(point, ibuff, obuff, new org.dkf.jed2k.protocol.client.PacketCombiner(), ses, transfer, peerInfo);
        } catch(ClosedChannelException e) {
            throw new JED2KException(ErrorCode.CHANNEL_CLOSED);
        } catch(IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        } catch(OutOfMemoryError e) {
            throw new JED2KException(ErrorCode.NO_MEMORY);
        } catch(Exception e) {
            throw new JED2KException(ErrorCode.INTERNAL_ERROR);
        }
    }

    @Override
    protected void onBytesRead(int n) { session.consumeDownload(n); }

    /**
     * Largest list of shared files a client may send us: eMule and aMule accept up to 2,000,000
     * bytes (aMule EMSocket.cpp, MAX_PACKET_SIZE). Without it, a list of more than about 1,500
     * files went past one block (190 KB) and the connection was cut (VF-1).
     */
    public static final int MAX_LIST_PACKET = 2_000_000;

    /**
     * We asked this client for its list of shared files and wait for it: only then may a list
     * packet go past one block (VF-1). Anything else, or a list nobody asked for, keeps the
     * 190 KB limit, so a peer cannot make us hold 2 MB buffers at will.
     */
    public volatile boolean expectingList = false;

    @Override
    protected int maxPacketSize(org.dkf.jed2k.protocol.PacketHeader h) {
        org.dkf.jed2k.protocol.PacketKey k = h.key();
        if (expectingList && remotePeerInfo.handshake
                && k.protocol == org.dkf.jed2k.protocol.PacketHeader.OP_EDONKEYPROT && k.packet == 0x4B) return MAX_LIST_PACKET;
        return super.maxPacketSize(h);
    }

    @Override
    public void onReadable() {
        // Download limit: wait for the bucket to refill (requests and hellos are tiny,
        // but they wait too so that nothing reads past the limit).
        if (session.downloadPaused()) {
            // something came: the source is not silent, we are the ones who wait
            stillWaiting();
            pauseReading();
            session.throttle(this);
            return;
        }
        if (transferringData) {
            try {
                onReceiveData();
            } catch(JED2KException e) {
                log.error("error on read in transfer data mode {}", e.toString());
                close(e.getErrorCode());
            } catch(RuntimeException e) {
                // données malformées : fermer la connexion, pas le thread Session
                log.error("runtime error on read in transfer data mode {}", e.toString());
                close(ErrorCode.INTERNAL_ERROR);
            }
        } else {
            super.onReadable();
        }
    }

    @Override
    public Endpoint getEndpoint() {
        return endpoint;
    }

    public final boolean hasEndpoint() {
        return endpoint.defined();
    }

    public final void connect() throws JED2KException {
        assert endpoint != null;
        super.connect(endpoint.toInetSocketAddress());
    }

    private class MiscOptions {
        public int aichVersion = 0;
        public int unicodeSupport = 0;
        public int udpVer = 0;
        public int dataCompVer = 0;
        public int supportSecIdent = 0;
        public int sourceExchange1Ver = 0;
        public int extendedRequestsVer = 0;
        public int acceptCommentVer = 0;
        public int noViewSharedFiles = 0;
        public int multiPacket = 0;
        public int supportsPreview = 0;

        public int intValue() {
            return  (aichVersion           << ((4*7)+1)) |
                    (unicodeSupport        << 4*7) |
                    (udpVer                << 4*6) |
                    (dataCompVer           << 4*5) |
                    (supportSecIdent       << 4*4) |
                    (sourceExchange1Ver    << 4*3) |
                    (extendedRequestsVer   << 4*2) |
                    (acceptCommentVer      << 4) |
                    (noViewSharedFiles     << 2) |
                    (multiPacket           << 1) |
                    supportsPreview;
        }

        public void assign(int value) {
            aichVersion          = (value >> (4*7+1)) & 0x07;
            unicodeSupport       = (value >> 4*7) & 0x01;
            udpVer               = (value >> 4*6) & 0x0f;
            dataCompVer          = (value >> 4*5) & 0x0f;
            supportSecIdent      = (value >> 4*4) & 0x0f;
            sourceExchange1Ver   = (value >> 4*3) & 0x0f;
            extendedRequestsVer  = (value >> 4*2) & 0x0f;
            acceptCommentVer     = (value >> 4) & 0x0f;
            noViewSharedFiles    = (value >> 2) & 0x01;
            multiPacket          = (value >> 1) & 0x01;
            supportsPreview      = value & 0x01;
        }
    }

    private class MiscOptions2 {
        private int value = 0;
        private static final int LARGE_FILE_OFFSET = 4;
        private static final int MULTIP_OFFSET = 5;
        private static final int SRC_EXT_OFFSET = 10;
        private static final int CAPTHA_OFFSET = 11;
        private static final int FILE_IDENT_OFFSET = 13;

        public boolean supportCaptcha() {
            return ((value >> CAPTHA_OFFSET) & 0x01) == 1;
        }

        /** Kad version of the client (eMule: bits 0 to 3), 0 when it runs no Kad. */
        public int kadVersion() {
            return value & 0x0F;
        }

        public boolean supportSourceExt2() {
            return ((value >> SRC_EXT_OFFSET) & 0x01) == 1;
        }

        public boolean supportExtMultipacket() {
            return ((value >> MULTIP_OFFSET) & 0x01) == 1;
        }

        public boolean supportLargeFiles() {
            return ((value >> LARGE_FILE_OFFSET) & 0x01) == 1;
        }

        /** eMule 0.50 file identifiers (OP_MULTIPACKET_EXT2, OP_HASHSETREQUEST2…). */
        public boolean supportFileIdentifiers() {
            return ((value >> FILE_IDENT_OFFSET) & 0x01) == 1;
        }

        public void setFileIdentifiers() {
            value |= 1 << FILE_IDENT_OFFSET;
        }

        /** eMule's Kad version nibble (bits 0 to 3). */
        public void setKadVersion(int version) {
            value = (value & ~0x0F) | (version & 0x0F);
        }

        public void setCaptcha() {
            value |= 1 << CAPTHA_OFFSET;
        }

        public void setSourceExt2() {
            value |= 1 << SRC_EXT_OFFSET;
        }

        public void setExtMultipacket() {
            value |= 1 << MULTIP_OFFSET;
        }

        /** Protocol obfuscation: supported (bit 7), requested (bit 8), required (bit 9). */
        public void setCrypt(int mode) {
            if (mode >= 1) value |= 1 << 7;
            if (mode >= 2) value |= 1 << 8;
            if (mode >= 3) value |= 1 << 9;
        }

        public boolean supportsCrypt() { return ((value >> 7) & 1) == 1; }
        public boolean requiresCrypt() { return ((value >> 9) & 1) == 1; }

        public void setLargeFiles() {
            value |= 1 << LARGE_FILE_OFFSET;
        }

        public void assign(int value) {
            this.value = value;
        }
    }

    public class RemotePeerInfo {
        public Endpoint point = new Endpoint();
        /** Server the client is logged on (its Hello): a low ID is only reachable through it. */
        public Endpoint serverPoint = new Endpoint();
        /** Its Kad buddy (CT_EMULE_BUDDYIP / BUDDYUDP), 0 when none. */
        public int buddyIp = 0;
        public int buddyPort = 0;
        /** ET_INCOMPLETEPARTS from its Hello (ICS), 0 when not announced. */
        public int incompletePartsVersion = 0;
        /** It sends and reads OP_FILEINCSTATUS, and we do too. */
        public boolean ics() { return incompletePartsVersion > 0 && session.settings.ics; }
        /** String-named Hello tags (Partage P2P extensions), by name. */
        public final java.util.Map<String, Tag> named = new java.util.HashMap<>();
        /** The client's user hash, from its Hello: what credits and the queue are keyed on. */
        public final Hash userHash = new Hash();
        public boolean handshake = false;
        /** Client UDP and Kad ports (CT_EMULE_UDPPORTS), 0 when not announced. */
        public int udpPort = 0;
        public int kadPort = 0;
        public String modName;
        public int version = 0;
        public String modVersion;
        public int modNumber = 0;
        /** CT_EMULE_VERSION: compatible client id (8 bits), then major, minor, update, build. */
        public int emuleVersion = -1;
        public MiscOptions misc1 = new MiscOptions();
        public MiscOptions2 misc2 = new MiscOptions2();
        public boolean supportsObfuscation() { return misc2.supportsCrypt(); }
        /** Chat captchas (eMule 0.49+): it can receive and answer one. */
        public boolean supportsCaptcha() { return misc2.supportCaptcha(); }
        /** Kad version announced in the Hello (CT_EMULE_MISCOPTIONS2), 0 without Kad. */
        public int kadVersion() { return misc2.kadVersion(); }
        /** Secure identification support announced by the client (bit 1 = v1, bit 2 = v2). */
        public int secureIdent() { return misc1.supportSecIdent; }
        /** Reads ratings and comments (OP_FILEDESC). */
        public boolean acceptsComments() { return misc1.acceptCommentVer >= 1; }
        /** AICH support announced by the client (eMule: bit 0). */
        public boolean supportsAich() { return (misc1.aichVersion & 0x01) != 0; }
        /** File identifiers announced by the client (misc options 2, bit 13), whatever our setting. */
        public boolean supportsFileIdentifiers() { return misc2.supportFileIdentifiers(); }
        /** Large files (above 4 GB) announced by the client (misc options 2, bit 4). */
        public boolean supportsLargeFiles() { return misc2.supportLargeFiles(); }
    }

    /**
     * Obfuscates this outgoing connection (call before connect): needs the client's user
     * hash, which keys the RC4 streams. Clients announce support in their Hello, servers
     * in source lists.
     */
    public void obfuscateTo(byte[] userHash) {
        if (userHash != null && userHash.length == 16 && session.obfuscationMode > 0) {
            obfuscation = org.dkf.jed2k.crypt.Obfuscation.outgoing(userHash, session.obfuscationPadding);
        }
    }

    /** State the client extension keeps on this connection (secure identification…). */
    public Object extTag = null;

    /**
     * temporary count all peer connections without endpoints(incoming) are different
     * @param o - peer connection
     * @return true if both peer connections have equals endpoint and false elsewhere
     */
    @Override
    public boolean equals(Object o) {
        if (o instanceof PeerConnection && ((PeerConnection)o).hasEndpoint() && hasEndpoint()) {
            return endpoint.equals(((PeerConnection) o).endpoint);
        }
        return false;
    }

    public HelloAnswer prepareHello(final HelloAnswer hello) throws JED2KException {
        hello.hash.assign(session.getUserAgent());
        //Utils.fingerprint(hello.getHash, (byte)'M', (byte)'L');
        hello.point.setIP(session.getClientId());
        // CX-36: the public port to the Internet; a peer of the local network reaches the listening port
        // itself. The loopback is not the local network: bridged peers (IPv6 links, NAT traversal) come
        // from the Internet through it.
        final boolean lan = hasEndpoint() && Utils.isLocalAddress(endpoint) && (Utils.ntohl(endpoint.getIP()) >>> 24) != 127;
        hello.point.setPort(lan ? session.getListenPort() : session.getAdvertisedPort());

        hello.properties.add(Tag.tag(Tag.CT_NAME, null, session.getClientName()));
        hello.properties.add(Tag.tag(Tag.CT_MOD_VERSION, null, session.getModName()));
        hello.properties.add(Tag.tag(Tag.CT_VERSION, null, session.getAppVersion()));
        // high 16 bits: Kad port; low: eD2k client UDP port. Kad port in both halves: like eMule, our
        // client UDP port is the Kad socket (buddy callbacks and UDP reasks arrive there).
        hello.properties.add(Tag.tag(Tag.CT_EMULE_UDPPORTS, null, ((session.kadPort & 0xFFFF) << 16) | (session.kadPort & 0xFFFF)));

        MiscOptions mo = new MiscOptions();
        mo.unicodeSupport = 1;
        mo.dataCompVer = session.getCompressionVersion();  // support data compression
        // others may ask for our shared files; the application answers or refuses (OP_ASKSHAREDDENIEDANS)
        mo.noViewSharedFiles = 0;
        // ratings and comments (OP_FILEDESC) are read and sent
        mo.acceptCommentVer = 1;
        // source exchange: we read versions 1 to 4 and answer with SX2 (setSourceExt2 below)
        mo.sourceExchange1Ver = session.settings.sourceExchange ? 4 : 0;
        // UDP version 4 (eMule): we answer OP_REASKFILEPING on our UDP port and reask our sources by UDP
        mo.udpVer = session.kadPort != 0 ? 4 : 0;
        ClientExtension ext = session.clientExtension;
        mo.supportSecIdent = ext != null ? ext.secureIdentLevel() & 0x07 : 0;
        // extended requests v1: requests carry the requester's parts (both ways)
        mo.extendedRequestsVer = 1;
        mo.aichVersion = ext != null ? ext.aichVersion() & 0x07 : 0;

        MiscOptions2 mo2 = new MiscOptions2();
        mo2.setCaptcha();
        mo2.setLargeFiles();
        if (session.settings.sourceExchange) mo2.setSourceExt2();
        mo2.setCrypt(session.obfuscationMode);
        // with this bit eMule no longer sends OP_REQUESTFILENAME, OP_SETREQFILEID nor
        // OP_HASHSETREQUEST to us, only OP_MULTIPACKET_EXT2 and OP_HASHSETREQUEST2 (answered below)
        if (session.settings.fileIdentifiers) mo2.setFileIdentifiers();
        // RS-44: our Kad version, as eMule announces it (it decides OP_FWCHECKUDPREQ and the TCP
        // OP_KAD_FWTCPCHECK_ACK, which we answer and read); 0 without Kad or in the 0x05 fallback
        org.dkf.jed2k.kad.DhtTracker kad = session.getDhtTracker();
        if (kad != null && !kad.isLegacyKad()) mo2.setKadVersion(kad.getKadVersion());

        hello.properties.add(Tag.tag(Tag.CT_EMULE_VERSION, null, (int)Utils.makeFullED2KVersion(ClientSoftware.SO_AMULE.value,
                session.getModMajorVersion(),
                session.getModMinorVersion(),
                session.getModBuildVersion())));

        hello.properties.add(Tag.tag(Tag.CT_EMULE_MISCOPTIONS1, null, mo.intValue()));
        hello.properties.add(Tag.tag(Tag.CT_EMULE_MISCOPTIONS2, null, mo2.value));
        if (session.settings.ics) hello.properties.add(Tag.tag(Tag.ET_INCOMPLETEPARTS, null, 1));
        if (ext != null) {
            try {
                hello.properties.addAll(ext.extraHelloTags(this));
            } catch (RuntimeException e) {
                log.warn("[hello] extension tags {}", e.toString());
            }
        }

        return hello;
    }

    private void assignRemotePeerInformation(HelloAnswer value) throws JED2KException {
        remotePeerInfo.userHash.assign(value.hash);
        remotePeerInfo.point.assign(value.point);
        remotePeerInfo.serverPoint.assign(value.serverPoint);
        Iterator<Tag> itr = value.properties.iterator();
        while(itr.hasNext()) {
            Tag tag = itr.next();
            if (tag.name() != null && !tag.name().isEmpty()) {
                if (remotePeerInfo.named.size() < 16) remotePeerInfo.named.put(tag.name(), tag);
                continue;
            }
            switch(tag.getId()) {
            case Tag.CT_NAME:
                remotePeerInfo.modName = tag.stringValue();
                break;
            case Tag.CT_VERSION:
                remotePeerInfo.version = tag.intValue();
                break;
            case Tag.CT_MOD_VERSION:
                if (tag.isStringTag()) remotePeerInfo.modVersion = tag.stringValue();
                else if (tag.isNumberTag()) remotePeerInfo.modNumber = tag.intValue();
                break;
            case Tag.CT_PORT:
                //m_options.m_nPort = p->asInt();
                break;
            case Tag.CT_EMULE_UDPPORTS:
                remotePeerInfo.udpPort = tag.intValue() & 0xFFFF;
                remotePeerInfo.kadPort = (tag.intValue() >>> 16) & 0xFFFF;
                break;
            case Tag.CT_EMULE_BUDDYIP:
                remotePeerInfo.buddyIp = tag.intValue();
                break;
            case Tag.CT_EMULE_BUDDYUDP:
                remotePeerInfo.buddyPort = tag.intValue() & 0xFFFF;
                break;
            case Tag.CT_EMULE_MISCOPTIONS1:
                remotePeerInfo.misc1.assign(tag.intValue());
                break;
            case Tag.CT_EMULE_MISCOPTIONS2:
                remotePeerInfo.misc2.assign(tag.intValue());
                break;

            // Special tag for Compat. Clients Misc options.
            case Tag.CT_EMULECOMPAT_OPTIONS:
                //  1 Operative System Info
                //  1 Value-based-type int tags (experimental!)
                //m_options.m_bValueBasedTypeTags   = (p->asInt() >> 1*1) & 0x01;
                //m_options.m_bOsInfoSupport        = (p->asInt() >> 1*0) & 0x01;
                break;
            case Tag.ET_INCOMPLETEPARTS:
                // NeoMule's ICS v2 uses a string here: only the numeric version is ours
                if (tag.isNumberTag()) remotePeerInfo.incompletePartsVersion = tag.intValue();
                break;
            case Tag.CT_EMULE_VERSION:
                //  8 Compatible Client ID
                //  7 Mjr Version (Doesn't really matter..)
                //  7 Min Version (Only need 0-99)
                //  3 Upd Version (Only need 0-5)
                //  7 Bld Version (Only need 0-99)
                remotePeerInfo.emuleVersion = tag.intValue();
                break;
            default:
                break;
            }
        }
    }

    @Override
    public void onServerIdChange(IdChange value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onServerInfo(ServerInfo value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onServerList(ServerList value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onServerMessage(Message value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onServerStatus(Status value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onSearchResult(SearchResult value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onCallbackRequestFailed(CallbackRequestFailed value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onCallbackRequestIncoming(CallbackRequestIncoming value) throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onFoundFileSources(FoundFileSources value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.PEER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientHello(Hello value) throws JED2KException {
        // extract client information
        log.debug("onClientHello");
        assignRemotePeerInformation(value);
        // An outgoing connection keeps the address we dialled: eMuleAI also says Hello first on
        // a uTP stream it accepted, and its Hello carries its low ID, not an address.
        if (peerInfo == null) endpoint.assign(value.point);
        Hash h = session.callbacks.get(value.point.getIP());
        Transfer t = null;

        log.debug("extracted hash {}", h!=null?h.toString():"null");

        if (h == null && remotePeerInfo.userHash != null) {
            // a firewalled Kad source calling back after our KADEMLIA_CALLBACK_REQ
            h = session.hashCallbacks.remove(remotePeerInfo.userHash);
        }

        if (h == null && remotePeerInfo.userHash != null) {
            // a source whose queue we wait in, connecting to give us an upload slot
            h = session.queued.transferFor(remotePeerInfo.userHash);
        }

        if (h != null) {
            session.callbacks.remove(value.point.getIP());
            t = session.transfers.get(h);
            log.debug("extracted transfer {}", t!=null?t.toString():"null");
        }

        if (banned()) return;
        write(prepareHello(new HelloAnswer()));
        handshakeDone();

        // attach incoming peer to transfer
        // will throw exception and close socket if transfer not in appropriate state
        if (t != null) {
            t.attachPeer(this);
            requestFile(t);
        }
    }

    @Override
    public void onClientHelloAnswer(HelloAnswer value)
            throws JED2KException {
        assignRemotePeerInformation(value);
        if (banned()) return;
        handshakeDone();
        if (transfer != null) {
            requestFile(transfer);
        }
    }

    /**
     * Asks the client for [t]: one OP_MULTIPACKET_EXT2 (name, status and sources) when it
     * announces file identifiers, as eMule 0.50 does, else the plain OP_REQUESTFILENAME.
     */
    private void requestFile(Transfer t) {
        if (!supportsFileIdentifiers()) {
            write(fileRequest(t));
            // VT-E25: eMule's SendFileRequest sends both at once; waiting for the name cost a round trip
            statusAsked = t.size() > Constants.PIECE_SIZE;
            if (statusAsked) write(new FileStatusRequest(t.getHash()));
            return;
        }
        boolean status = t.size() > Constants.PIECE_SIZE;
        int sx = session.sourceExchange.wantAsk(this, t);
        if (sx >= 0) {
            session.sourceExchange.markAsked(this, t);
            sxInRequest = true;
        }
        write(new MultiPacketExt2(identifierOf(t), fileRequest(t), status, sx));
    }

    /** VT-E25: the part status was asked for with the name: its answer comes by itself. */
    private boolean statusAsked = false;

    /** Our identifier of [t]: its MD4 and size, and its AICH root only when a link gave it. */
    private FileIdentifier identifierOf(Transfer t) {
        byte[] aich = null;
        ClientExtension ext = session.clientExtension;
        if (ext != null) {
            try {
                aich = ext.aichRootFor(t.getHash());
            } catch (RuntimeException e) {
                log.warn("[ident] extension {}", e.toString());
            }
        }
        return new FileIdentifier(t.getHash(), t.size(), aich);
    }

    /** The source request went inside our OP_MULTIPACKET_EXT2: its answer may still come. */
    private boolean sxInRequest = false;

    /** The client announced file identifiers, and we use them (Settings.fileIdentifiers). */
    public boolean supportsFileIdentifiers() {
        return session.settings.fileIdentifiers && remotePeerInfo.misc2.supportFileIdentifiers();
    }

    /** Our file request; with our parts when the other client reads extended requests. */
    private FileRequest fileRequest(Transfer t) {
        // We announce extended requests: eMule and aMule then refuse a plain 16-byte request, whatever they announce.
        int ed2kParts = (int) (t.size() / Constants.PIECE_SIZE + 1);
        if (!t.hasPicker()) return new FileRequest(t.getHash(), 1, null, ed2kParts, -1);
        int n = t.getPicker().getPieceCount();
        boolean[] have = new boolean[n];
        boolean any = false;
        for (int i = 0; i < n; i++) { have[i] = t.getPicker().havePiece(i); any |= have[i]; }
        // "0 parts" means "I have nothing yet" for eMule
        return new FileRequest(t.getHash(), 1, any ? have : null, ed2kParts, -1);
    }

    /** True (and the connection closed) when the client is banned or its address filtered. */
    private boolean banned() {
        // Obfuscation required: never talk in the clear (eMule's "require" setting).
        if (session.obfuscationMode >= 3 && !isObfuscated()) {
            log.debug("{} plain connection refused: obfuscation required", this);
            close(ErrorCode.OBFUSCATION_REQUIRED);
            return true;
        }
        PeerFilter f = session.peerFilter;
        if (f == null) return false;
        java.net.InetSocketAddress a = socketAddress();
        java.net.InetAddress ip = a != null ? a.getAddress() : null;
        boolean no = (ip != null && f.blocked(ip))
                || (remotePeerInfo.userHash != null && f.bannedUser(remotePeerInfo.userHash, ip));
        if (no) close(ErrorCode.NO_ERROR);
        return no;
    }

    private void handshakeDone() {
        remotePeerInfo.handshake = true;
        ClientExtension ext = session.clientExtension;
        if (ext != null) ext.onHelloDone(this);
        UploadHandler u = session.uploadHandler;
        if (u != null) u.onHandshake(this);
    }

    @Override
    public void onUnknownPacket(org.dkf.jed2k.protocol.UnknownPacket value) throws JED2KException {
        log.debug("{} << packet {}", endpoint, value);
        if (value.payload != null && value.protocol == (byte) 0xC5 && (value.opcode == OP_FWCHECKUDPREQ || value.opcode == OP_KAD_FWTCPCHECK_ACK)) {
            onKadTcp(value.opcode, value.payload);
            return;
        }
        if (value.payload != null && value.protocol == (byte) 0xC5 && session.sourceExchange.onPacket(this, value.opcode, value.payload)) return;
        if (value.payload != null && value.protocol == (byte) 0xC5 && value.opcode == OP_FILEINCSTATUS) {
            onFileIncStatus(value.payload);
            return;
        }
        ClientExtension ext = session.clientExtension;
        if (ext != null && value.payload != null) ext.onPacket(this, value.protocol, value.opcode, value.payload);
    }

    // ---- upload side: everything is delegated to the session's UploadHandler ----

    /** Extra state the upload handler keeps on this connection. */
    public Object uploadTag = null;
    long lastSend = Time.currentTime();

    public RemotePeerInfo remote() { return remotePeerInfo; }

    /** Runs [r] on the session thread (where packets are sent), from any thread. */
    public void post(final Runnable r) { session.post(r); }

    /** Never closed for inactivity (a buddy connection, which can stay idle for minutes). */
    public volatile boolean keepAlive = false;

    /** Queues a packet built by the upload handler. */
    public void send(org.dkf.jed2k.protocol.RawPacket p) {
        lastSend = Time.currentTime();
        write(p);
    }

    /** Queues one of jed2k's packet classes built by the upload handler (OP_MULTIPACKETANSWER_EXT2…). */
    public void sendPacket(org.dkf.jed2k.protocol.Serializable p) {
        lastSend = Time.currentTime();
        write(p);
    }

    /** Bytes still waiting to go out on this connection (for pacing the upload). */
    public int pendingBytes() { return pendingOutgoingBytes(); }

    public void closeUpload() { if (!isDisconnecting()) close(ErrorCode.NO_ERROR); }

    public boolean isClosed() { return isDisconnecting(); }

    /** Data compression announced by the client (eMule's zlib parts). */
    /** The transfer this connection downloads for (null for upload-only connections). */
    public Transfer downloadTransfer() { return transfer; }

    public boolean supportsCompression() { return remotePeerInfo.misc1.dataCompVer > 0; }

    public boolean supportsLargeFiles() { return remotePeerInfo.misc2.supportLargeFiles(); }

    public String remoteName() { return remotePeerInfo.modName; }

    /** The client's software and version, as eMule shows it ("eMule v0.70b", "aMule 2.3.3"…); null before its hello. */
    public String software() {
        if (!remotePeerInfo.handshake && remotePeerInfo.modName == null) return null;
        return ClientSoftware.describe(remotePeerInfo.emuleVersion, remotePeerInfo.version, remotePeerInfo.userHash.getValue(), remotePeerInfo.modVersion);
    }

    /** Where the client listens: its IP (high ID) and TCP port, from its Hello. */
    public Endpoint remotePoint() { return remotePeerInfo.point; }
    public Endpoint remoteServerPoint() { return remotePeerInfo.serverPoint; }

    /** Remote user hash once the hello exchange is done, else null. */
    public Hash userHash() { return remotePeerInfo.handshake || !remotePeerInfo.userHash.equals(new Hash()) ? remotePeerInfo.userHash : null; }

    /** Where the client listens: the socket's address with the port from its hello. */
    public Endpoint remoteListenEndpoint() {
        java.net.InetSocketAddress a = socketAddress();
        if (a == null) return getEndpoint();
        return new Endpoint(Endpoint.fromInet(a).getIP(), remotePeerInfo.point.getPort());
    }

    public int remoteUdpPort() { return remotePeerInfo.udpPort; }

    /** Source exchange the client understands: 2 for SX2, else its SX1 version. */
    public boolean remoteSupportsSx2() { return remotePeerInfo.misc2.supportSourceExt2(); }
    public int remoteSx1Version() { return remotePeerInfo.misc1.sourceExchange1Ver; }

    /** eMule crypt options of the client (bit 0 supported, 1 requested, 2 required). */
    public int remoteCryptOptions() {
        int v = remotePeerInfo.misc2.value;
        return ((v >> 7) & 1) | (((v >> 8) & 1) << 1) | (((v >> 9) & 1) << 2);
    }

    public int remoteUdpVersion() { return remotePeerInfo.misc1.udpVer; }

    /** Number of the queue we sit in at this client (0: none), from OP_QUEUERANKING. */
    public volatile int queueRank = 0;

    /** Ask again over this open connection (we are queued and firewalled). */
    void reaskOverTcp() {
        if (transfer != null && !isDisconnecting()) write(new StartUpload(transfer.getHash()));
    }

    void closeQuietly() { if (!isDisconnecting()) close(ErrorCode.NO_ERROR); }

    /** Address the connection really comes from. */
    public java.net.InetSocketAddress socketAddress() {
        if (proxyTarget != null) return proxyTarget;
        try { return (java.net.InetSocketAddress) socket.getRemoteAddress(); } catch (Exception e) { return null; }
    }

    @Override
    public void onStartUpload(StartUpload value) throws JED2KException {
        UploadHandler u = session.uploadHandler;
        if (u != null) u.onStartUpload(this, value.equals(Hash.INVALID) ? null : value);
    }

    @Override
    public void onRequestParts32(RequestParts32 value) throws JED2KException { requestParts(value); }

    @Override
    public void onRequestParts64(RequestParts64 value) throws JED2KException { requestParts(value); }

    private void requestParts(RequestParts<?> value) {
        UploadHandler u = session.uploadHandler;
        if (u == null) return;
        long[] b = new long[Constants.PARTS_IN_REQUEST];
        long[] e = new long[Constants.PARTS_IN_REQUEST];
        for (int i = 0; i < Constants.PARTS_IN_REQUEST; i++) {
            b[i] = value.getBeginOffset(i).longValue();
            e[i] = value.getEndOffset(i).longValue();
        }
        u.onRequestParts(this, value.getHash(), b, e);
    }

    @Override
    public void onCancelTransfer(CancelTransfer value) throws JED2KException {
        UploadHandler u = session.uploadHandler;
        if (u != null) u.onCancel(this);
    }

    @Override
    protected void onOutgoingDrained() {
        UploadHandler u = session.uploadHandler;
        if (u != null && uploadTag != null && !isDisconnecting()) u.onDrained(this);
    }

    @Override
    public void onEndDownload(EndDownload value) throws JED2KException {
        UploadHandler u = session.uploadHandler;
        if (u != null) u.onCancel(this);
    }

    @Override
    public void onClientExtHello(ExtHello value) throws JED2KException {
        ExtHelloAnswer answer = new ExtHelloAnswer();
        answer.version.assign(0x10); // temp value
        answer.properties.add(tag(Tag.ET_COMPRESSION, null, 0));
        answer.properties.add(tag(Tag.ET_UDPPORT, null, 0));
        answer.properties.add(tag(Tag.ET_UDPVER, null, 0));
        answer.properties.add(tag(Tag.ET_SOURCEEXCHANGE, null, 0));
        answer.properties.add(tag(Tag.ET_COMMENTS, null, 0));
        answer.properties.add(tag(Tag.ET_EXTENDEDREQUEST, null, 0));
        answer.properties.add(tag(Tag.ET_COMPATIBLECLIENT, null, ClientSoftware.SO_AMULE.value)); // TODO - check it
        answer.properties.add(tag(Tag.ET_FEATURES, null, 0));
        answer.properties.add(tag(Tag.ET_MOD_VERSION, null, session.settings.version));
        write(answer);
    }

    @Override
    public void onClientExtHelloAnswer(ExtHelloAnswer value)
            throws JED2KException {
        // TODO Auto-generated method stub

    }

    @Override
    protected void onConnect() throws JED2KException {
        write(prepareHello(new Hello()));
    }

    @Override
    protected void onDisconnect(BaseErrorCode ec) {
        // being queued is not a failure: the source is asked again later; nor is a link that ends after our turn
        boolean endedAfterTurn = turnOver && (ec == ErrorCode.END_OF_STREAM || ec == ErrorCode.IO_EXCEPTION || ec == ErrorCode.CONNECTION_TIMEOUT);
        if (!endedAfterTurn && ec != ErrorCode.NO_ERROR && ec != ErrorCode.QUEUE_RANKING && ec != ErrorCode.NO_NEEDED_PARTS) failed = true;
        if (availabilityCounted && transfer != null && transfer.hasPicker()) {
            transfer.getPicker().removeAvailability(remotePieces);
            availabilityCounted = false;
        }
        if (incompleteCounted && transfer != null && transfer.hasPicker()) {
            transfer.getPicker().removeIncomplete(remoteIncomplete);
            incompleteCounted = false;
        }
        UploadHandler u = session.uploadHandler;
        if (u != null) {
            try { u.onDisconnect(this); } catch (RuntimeException e) { log.error("upload handler on disconnect {}", e.toString()); }
        }
        ClientExtension ext = session.clientExtension;
        if (ext != null) {
            try { ext.onDisconnect(this); } catch (RuntimeException e) { log.error("client extension on disconnect {}", e.toString()); }
        }

        if (transfer != null) {
            transfer.addStats(statistics());
            abortAllRequests();
            session.noLongerWaiting(this);
            transfer.removePeerConnection(this);
            transfer = null;
        }

        session.closeConnection(this);
    }

    // vrai si la connexion n'est rattachée à aucun transfert
    boolean hasNoTransfer() {
        return transfer == null;
    }

    @Override
    void secondTick(long tickIntervalMS) {
        if (isDisconnecting()) return;

        // calculate statistics
        super.secondTick(tickIntervalMS);
        if (!downloadQueue.isEmpty()) busyRate = statistics().downloadPayloadRate();

        // check timeout on connection; an upload in progress counts as activity, and a
        // queued client waits for our answer, so the upload handler's own timers rule then
        long lastActivity = Math.max(lastReceive, uploadTag != null ? lastSend : 0);
        if (isConnecting() && Time.currentTime() - lastActivity > session.settings.connectTimeout * 1000L) {
            close(ErrorCode.CONNECTION_TIMEOUT);
        } else if (closeAt != 0 && Time.currentTime() >= closeAt) {
            close(ErrorCode.NO_NEEDED_PARTS);
        } else if (lingerUntil != 0 && Time.currentTime() >= lingerUntil) {
            lingerUntil = 0;
            if (uploadTag != null) {
                // we upload to it on this connection meanwhile: the upload handler's timers rule
                keepAlive = false;
            } else {
                close(ErrorCode.QUEUE_RANKING);
            }
        } else if (idleSince != 0 && !transferringData) {
            // silent because we ask nothing: not a failure of the source
            requestBlocks();
        } else if (!keepAlive && closeAt == 0 && Time.currentTime() - lastActivity > session.settings.peerConnectionTimeout*1000) {
            close(ErrorCode.CONNECTION_TIMEOUT);
        }
    }

    @Override
    public void onClientFileRequest(FileRequest value)
            throws JED2KException {
        UploadHandler u = session.uploadHandler;
        if (u != null && u.onFileRequest(this, value)) return;
        // not shared: eMule's answer, the connection stays usable for our own requests
        write(new NoFileStatus(value));
    }

    @Override
    public void onClientFileAnswer(FileAnswer value)
            throws JED2KException {
        log.debug("<< file answer {} {}"
                , endpoint
                , value);

        if (transfer != null && value.hash.equals(transfer.getHash())) {
            if (statusAsked) statusAsked = false; else askStatus();
        } else {
            close(ErrorCode.NO_TRANSFER);
        }
    }

    /** The name came: ask for the part status (or take it as whole for a one-part file). */
    private void askStatus() throws JED2KException {
        if (transfer.size() <= Constants.PIECE_SIZE) {
            // eMule's SendFileRequest: no OP_SETREQFILEID for a file of one part (eMuleAI
            // answers it with "no file"); the source has the whole part.
            log.debug("one-part file, no status request >> {}", endpoint);
            FileStatusAnswer whole = new FileStatusAnswer();
            whole.hash.assign(transfer.getHash());
            onClientFileStatusAnswer(whole);
            return;
        }
        log.debug("file status request >> {}", endpoint);
        write(new FileStatusRequest(transfer.getHash()));
    }

    /**
     * An AICH root [aich] the source gave for our transfer (in OP_MULTIPACKETANSWER_EXT2): another
     * root than the link's is another file (eMule's CompareRelaxed), the connection is closed and
     * false returned; else it counts as a vote, exactly like OP_AICHFILEHASHANS.
     */
    private boolean aichAnswer(byte[] aich) {
        ClientExtension ext = session.clientExtension;
        if (ext == null) return true;
        byte[] ours = null;
        try {
            ours = ext.aichRootFor(transfer.getHash());
        } catch (RuntimeException e) {
            log.warn("[ident] extension {}", e.toString());
        }
        if (ours != null && !java.util.Arrays.equals(ours, aich)) {
            close(ErrorCode.WRONG_FILE_IDENTIFIER);
            return false;
        }
        byte[] p = new byte[16 + FileIdentifier.AICH_SIZE];
        System.arraycopy(transfer.getHash().getValue(), 0, p, 0, 16);
        System.arraycopy(aich, 0, p, 16, FileIdentifier.AICH_SIZE);
        try {
            ext.onPacket(this, (byte) 0xC5, MultiPacketAnswerExt2.OP_AICHFILEHASHANS, p);
        } catch (RuntimeException e) {
            log.warn("[ident] extension {}", e.toString());
        }
        return true;
    }

    /** OP_MULTIPACKETANSWER_EXT2: name, status and the AICH root of the file we asked for. */
    @Override
    public void onClientMultiPacketAnswerExt2(MultiPacketAnswerExt2 value) throws JED2KException {
        log.debug("{} << {}", endpoint, value);
        if (transfer == null || !value.id.md4.equals(transfer.getHash()) || (value.id.size != 0 && value.id.size != transfer.size())) {
            close(ErrorCode.NO_TRANSFER);
            return;
        }
        // the identifier's root, then a legacy 0x9D: both as OP_AICHFILEHASHANS, as eMule's
        // ProcessAICHFileHash (one vote per address, so the second only replaces the first)
        if (value.id.aich != null && !aichAnswer(value.id.aich)) return;
        if (value.aichAnswer != null && !aichAnswer(value.aichAnswer)) return;
        if (value.status != null) {
            onClientFileStatusAnswer(value.status);
        } else {
            // no status in it (one part, or a client that left it out): as after OP_REQFILENAMEANSWER
            askStatus();
        }
    }

    @Override
    public void onClientFileStatusRequest(FileStatusRequest value)
            throws JED2KException {
        UploadHandler u = session.uploadHandler;
        if (u != null && u.onFileStatusRequest(this, value)) return;
        write(new NoFileStatus(value));
    }

    @Override
    public void onClientFileStatusAnswer(FileStatusAnswer value)
            throws JED2KException {
        log.debug("{} << file status answer", endpoint);
        if (availabilityCounted && transfer != null && transfer.hasPicker()) transfer.getPicker().removeAvailability(remotePieces);
        remotePieces = value.bitfield;
        if (transfer != null) remotePieces.onlyFirst(transfer.numPieces());
        availabilityCounted = false;
        Peer peer = getPeer();
        if (peer != null) {
            peer.answers();
            peer.parts = remotePieces;
            peer.clientName = remotePeerInfo.modName;
            peer.software = software();
        }
        if (transfer != null && transfer.hasPicker()) {
            PiecePicker picker = transfer.getPicker();
            if (!picker.hasNeededPieces(remotePieces)) {
                // eMule's "no needed parts": asked again 29 minutes later, dropped after a while
                if (peer != null) {
                    if (peer.noNeededSince == 0) peer.noNeededSince = Time.currentTime();
                    peer.setNextConnection(Time.currentTime() + QueuedSources.reaskAfter());
                }
                // A corrupt part of ours waits for AICH recovery data, and this client can send it:
                // keep the link a minute (the request goes out from the client extension).
                if (remotePeerInfo.supportsAich() && transfer.hasAichPendingIn(remotePieces)) {
                    holdForAich = true;
                    sxInRequest = false;
                    closeAt = Time.currentTime() + Time.seconds(60);
                    session.sourceExchange.maybeAsk(this, transfer);
                    return;
                }
                // its other sources may have what we need: wait a little for the answer before closing
                boolean askedBefore = sxInRequest;
                sxInRequest = false;
                if (askedBefore || session.sourceExchange.maybeAsk(this, transfer)) {
                    closeAt = Time.currentTime() + Time.seconds(20);
                } else {
                    close(ErrorCode.NO_NEEDED_PARTS);
                }
                return;
            }
            if (peer != null) peer.noNeededSince = 0;
            sxInRequest = false;
            picker.addAvailability(remotePieces);
            availabilityCounted = true;
            session.sourceExchange.maybeAsk(this, transfer);
        }
        if (transfer != null) {
            if (transfer.size() >= Constants.PIECE_SIZE && transfer.hasHashSet()) {
                // part hashes already known (an earlier source, or the link's p=)
                startUploadOrRequest();
            } else if (transfer.size() >= Constants.PIECE_SIZE) {
                if (supportsFileIdentifiers() && !legacyHashSet) {
                    write(new HashSetRequest2(identifierOf(transfer), HashSetRequest2.MD4));
                } else {
                    write(new HashSetRequest(transfer.getHash()));
                }
            } else {
                // file contains only one getHash, so set getHash set with that one getHash
                final Hash h = value.hash;
                if (transfer.getHash().equals(value.hash)) {
                    transfer.setHashSet(h, new ArrayList<Hash>() {{
                        add(h);
                    }});
                    startUploadOrRequest();
                } else {
                    log.warn("getHash from response {} mismatch transfer's getHash {}"
                        , value.hash
                        , transfer.getHash());
                    close(ErrorCode.HASH_MISMATCH);
                }
            }
        } else {
            close(ErrorCode.NO_TRANSFER);
        }
    }

    /**
     * OP_MULTIPACKET_EXT2: an eMule 0.50+ client asks at once for the name, status and sources of
     * a file. Answered by the upload handler (OP_MULTIPACKETANSWER_EXT2), else OP_FILEREQANSNOFIL
     * with the plain hash as eMule does; an unreadable identifier is ignored, the connection kept.
     */
    @Override
    public void onClientMultiPacketExt2(MultiPacketExt2 value) throws JED2KException {
        log.debug("{} << {}", endpoint, value);
        if (!value.valid) return;
        UploadHandler u = session.uploadHandler;
        if (u != null && u.onMultiPacketExt2(this, value)) {
            // eMule sends the sources in their own packet
            if (value.sxVersion >= 0) {
                try {
                    session.sourceExchange.onRequest(this, value.sxVersion, value.id.md4.getValue());
                } catch (RuntimeException e) {
                    log.debug("[sx] bad request in multipacket from {}: {}", endpoint, e.toString());
                }
            }
            return;
        }
        write(new NoFileStatus(value.id.md4));
    }

    /**
     * OP_HASHSETREQUEST2: answered by the upload handler (OP_HASHSETANSWER2). eMule drops a client
     * asking for a file it does not share; we only ignore it, the client may get another file from us.
     */
    @Override
    public void onClientHashSetRequest2(HashSetRequest2 value) throws JED2KException {
        log.debug("{} << {}", endpoint, value);
        if (!value.valid) return;
        UploadHandler u = session.uploadHandler;
        if (u == null || !u.onHashSetRequest2(this, value)) log.debug("{} hashset request 2 for {} not answered", endpoint, value.id);
    }

    @Override
    public void onClientHashSetRequest(HashSetRequest value)
            throws JED2KException {
        UploadHandler u = session.uploadHandler;
        if (u != null && u.onHashSetRequest(this, value)) return;
        close(ErrorCode.NO_ERROR);
    }

    @Override
    public void onClientHashSetAnswer(HashSetAnswer value)
            throws JED2KException {
        log.debug("{} << hashset answer", endpoint);
        if (transfer != null) {
            acceptHashSet(value.getHash(), value.getParts());
        } else {
            close(ErrorCode.NO_TRANSFER);
        }
    }

    /** Part hashes [parts] for the file [hash]: checked against the transfer, then the download goes on. */
    private void acceptHashSet(Hash hash, java.util.Collection<Hash> parts) {
        int pieceCount = transfer.getPicker().getPieceCount();
        int partsCount = parts.size();
        // taille multiple exacte de PIECE_SIZE : eMule ajoute le hachage d'une partie vide
        boolean extraPart = (transfer.size() % Constants.PIECE_SIZE == 0) && partsCount == pieceCount + 1;
        if (transfer.getHash().equals(hash)
                && partsCount > 0
                && transfer.getHash().equals(Hash.fromHashSet(parts))
                && (pieceCount == partsCount || extraPart)) {
            ArrayList<Hash> list = new ArrayList<Hash>(parts);
            // hachage vérifié sur toutes les parties, on retire la dernière (vide)
            if (extraPart) list.remove(list.size() - 1);
            transfer.setHashSet(hash, list);
            startUploadOrRequest();
        } else {
            log.warn("incorrect getHash set answer {} for transfer getHash {}"
                , hash
                , transfer.getHash());
            close(ErrorCode.WRONG_HASHSET);
        }
    }

    /** OP_HASHSETANSWER2: the MD4 part hashes we asked for (the AICH ones are not asked for yet). */
    @Override
    public void onClientHashSetAnswer2(HashSetAnswer2 value) throws JED2KException {
        log.debug("{} << {}", endpoint, value);
        if (transfer == null) {
            close(ErrorCode.NO_TRANSFER);
            return;
        }
        if (!value.id.md4.equals(transfer.getHash()) || (value.id.size != 0 && value.id.size != transfer.size())) {
            close(ErrorCode.WRONG_FILE_IDENTIFIER);
            return;
        }
        if (value.md4Parts == null) {
            // "possibly empty" answer: eMule keeps the client and asks again later; it still
            // answers the old OP_HASHSETREQUEST, so ask that once on this connection
            if (!legacyHashSet) {
                log.debug("{} no MD4 hashset in answer, asking with OP_HASHSETREQUEST", endpoint);
                legacyHashSet = true;
                write(new HashSetRequest(transfer.getHash()));
                return;
            }
            log.debug("{} no MD4 hashset in answer", endpoint);
            close(ErrorCode.WRONG_HASHSET);
            return;
        }
        acceptHashSet(value.md4Root, value.md4Parts);
    }

    /** OP_HASHSETANSWER2 came without the MD4 set: the part hashes are asked with OP_HASHSETREQUEST on this connection. */
    private boolean legacyHashSet = false;

    @Override
    public void onClientNoFileStatus(NoFileStatus value)
            throws JED2KException {
        log.debug("{} << no file", getEndpoint());
        // it no longer has the file: asked again at eMule's pace (29 min), not every half minute, which bans
        if (getPeer() != null) getPeer().setNextConnection(Time.currentTime() + QueuedSources.reaskAfter());
        close(ErrorCode.FILE_NOT_FOUND);
    }

    @Override
    public void onClientOutOfParts(OutOfParts value)
            throws JED2KException {
        log.debug("{} << out of part requests", endpoint);
        if (transfer == null) {
            close(ErrorCode.OUT_OF_PARTS);
            return;
        }
        // The normal end of a turn (eMule gives about one part at a time), not a failure: the source has
        // put us back in its queue and tells our rank right after, on this connection. Counted as a
        // failure, a good source came after the others, then was dropped for good after ten turns.
        turnOver = true;
        idleSince = 0;
        servedSince = 0;
        abortAllRequests();
        Peer peer = transfer.listedPeer(this);
        if (peer != null) {
            if (statistics().totalPayloadDownload() > 0) peer.setFailCount(0);
            // never asked again before eMule's own delay, even when it cannot be remembered as queued
            peer.setNextConnection(Time.currentTime() + QueuedSources.reaskAfter());
        }
        waitInQueue(0);
    }

    /** Our turn at this source ended (OP_OUTOFPARTREQS): nothing is asked until it gives another one. */
    private boolean turnOver = false;

    @Override
    public void onAcceptUpload(AcceptUpload value) throws JED2KException {
        log.debug("{} << accept upload", endpoint);
        turnOver = false;
        servedSince = 0;
        queueRank = 0;
        keepAlive = false;
        lingerUntil = 0;
        Hash uh = userHash();
        if (uh != null) session.queued.served(uh);
        // a source that gives us a slot right after connecting: wait for its file status first
        if (remotePieces == null) {
            acceptPending = true;
            return;
        }
        requestBlocks();
    }

    /** Nothing to download here: closed once the source exchange answer came (or at this time). */
    private long closeAt = 0;

    void onSourcesAnswered() {
        if (closeAt != 0 && !holdForAich) close(ErrorCode.NO_NEEDED_PARTS);
    }

    /** Kept open, with nothing to download, because it may send AICH recovery data. */
    private boolean holdForAich = false;

    /** The AICH answer came (or will not): the held link may close now. */
    public void releaseAichHold() {
        if (holdForAich) { holdForAich = false; if (closeAt != 0) closeAt = Time.currentTime(); }
    }

    /** This source's parts are counted in the picker's availability. */
    private boolean availabilityCounted = false;

    // ---- Intelligent Chunk Selection (eMule mods) ----

    /** eMule mods' OP_FILEINCSTATUS (OP_EMULEPROT): hash, part count, bits of the parts started. */
    public static final byte OP_FILEINCSTATUS = (byte) 0x8E;
    /** Kad 6+: {@code <intern Kad port 2><extern Kad port 2><sender verify key 4>}, answered over Kad UDP. */
    public static final byte OP_FWCHECKUDPREQ = (byte) 0xA7;
    /** Kad 7+: empty, our TCP port was reached by a node we asked (replaces KADEMLIA_FIREWALLED_ACK_RES). */
    public static final byte OP_KAD_FWTCPCHECK_ACK = (byte) 0xA8;

    /**
     * RS-44: eMule's TCP Kad opcodes (ListenSocket.cpp), handled only when our hello announced
     * a Kad version that implies them (not in the 0x05 fallback, which announces none).
     */
    private void onKadTcp(byte opcode, byte[] payload) {
        org.dkf.jed2k.kad.DhtTracker kad = session.getDhtTracker();
        if (kad == null || kad.isLegacyKad()) return;
        // the address the connection comes from (eMule's GetConnectIP), not the hello's: a Kad-only
        // client announces a low ID there
        java.net.InetSocketAddress from = socketAddress();
        java.net.InetAddress ip = from != null ? from.getAddress() : null;
        // bridged peers (IPv6 links, NAT traversal) come through the loopback: not their address
        if (!(ip instanceof java.net.Inet4Address) || ip.isLoopbackAddress() || ip.isAnyLocalAddress()) return;
        if (opcode == OP_KAD_FWTCPCHECK_ACK) {
            kad.tcpFirewallAck(ip);
            return;
        }
        if (payload.length < 8) return;
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int intern = b.getShort() & 0xFFFF;
        int extern = b.getShort() & 0xFFFF;
        int senderKey = b.getInt();
        // eMule tells the asker its result may be biased when it already transfers with it
        boolean busy = transfer != null || uploadTag != null;
        kad.answerUdpFirewallCheck(ip, intern, extern, senderKey, busy);
    }

    /** Parts the source has started without having them whole (OP_FILEINCSTATUS). */
    private BitField remoteIncomplete = null;
    private boolean incompleteCounted = false;

    /** Parts it has started; a bad packet is ignored, never a reason to drop a source. */
    private void onFileIncStatus(byte[] p) {
        if (!session.settings.ics || transfer == null || !transfer.hasPicker()) return;
        PiecePicker picker = transfer.getPicker();
        BitField bf = parseIncStatus(p, transfer.getHash(), picker.getPieceCount());
        if (bf == null) return;
        if (incompleteCounted) picker.removeIncomplete(remoteIncomplete);
        remoteIncomplete = bf;
        picker.addIncomplete(bf);
        incompleteCounted = true;
    }

    /**
     * OP_FILEINCSTATUS body for [hash] with [pieces] parts: the started parts, or null when it is
     * for another file or malformed. eMule counts one more part when the size is a multiple of
     * the part size; a count of 0 means none.
     */
    public static BitField parseIncStatus(byte[] p, Hash hash, int pieces) {
        if (p == null || p.length < 18) return null;
        if (!java.util.Arrays.equals(java.util.Arrays.copyOf(p, 16), hash.getValue())) return null;
        int count = (p[16] & 0xFF) | ((p[17] & 0xFF) << 8);
        if (count != 0 && count != pieces && count != pieces + 1) return null;
        if (p.length < 18 + (count + 7) / 8) return null;
        BitField bf = new BitField(pieces);
        for (int i = 0; i < Math.min(count, pieces); i++) {
            if (((p[18 + i / 8] >> (i % 8)) & 1) != 0) bf.setBit(i);
        }
        return bf;
    }

    /** OP_ACCEPTUPLOADREQ came before the file status: start once the handshake is done. */
    private boolean acceptPending = false;

    /**
     * How long a queued source's connection stays open after OP_QUEUERANKING when we do not
     * keep it (we are reachable, the source will connect back). aMule and eMule queue a client
     * even with a slot free when another slot started less than a second ago, then give it at
     * their next queue pass on the connection they believe open (AddUpNextClient sends
     * OP_ACCEPTUPLOADREQ on it): closed at once, that slot was lost, the source counted us as
     * uploading and stayed silent to our UDP reasks (#127). eMule itself keeps the connection
     * until its own timeout.
     */
    public static final long QUEUE_LINGER = Time.seconds(10);
    /** End of that wait (0: none). */
    private long lingerUntil = 0;

    /** End of the file handshake: ask for a slot, or start at once if the source already gave one. */
    private void startUploadOrRequest() {
        if (acceptPending) {
            acceptPending = false;
            requestBlocks();
        } else {
            write(new StartUpload(transfer.getHash()));
        }
    }

    @Override
    public void onQueueRanking(QueueRanking value) throws JED2KException {
        int rank = value.rank & 0xFFFF;
        log.debug("{} << queue ranking {} ", endpoint, rank);
        waitInQueue(rank);
    }

    /** This source holds us in its queue, at [rank] (0: not told yet). */
    private void waitInQueue(int rank) {
        queueRank = rank;
        // some clients give the rank without OP_OUTOFPARTREQS: our turn is over all the same
        turnOver = true;
        idleSince = 0;
        servedSince = 0;
        abortAllRequests();
        // eMule waits in the queue (DS_ONQUEUE) instead of dropping the source
        int queued = session.queued.onRanking(this, transfer, rank);
        if (queued == QueuedSources.KEPT) {
            keepAlive = true;
            // told twice at the end of a turn (OP_OUTOFPARTREQS, then the rank): the last answer rules
            lingerUntil = 0;
            return;
        }
        if (queued == QueuedSources.QUEUED) {
            // queued and not kept (we are reachable, or MAX_KEPT links are already kept):
            // closed a little later, not at once (see QUEUE_LINGER)
            keepAlive = true;
            lingerUntil = Time.currentTime() + QUEUE_LINGER;
            return;
        }
        close(ErrorCode.QUEUE_RANKING);
    }

    @Override
    public void onClientSendingPart32(SendingPart32 value)
            throws JED2KException {
        receiveData(PeerRequest.mk_request(value.beginOffset.longValue(), value.endOffset.longValue()), false);
    }

    @Override
    public void onClientSendingPart64(SendingPart64 value)
            throws JED2KException {
        receiveData(PeerRequest.mk_request(value.beginOffset.longValue(), value.endOffset.longValue()), false);
    }

    @Override
    public void onClientCompressedPart32(CompressedPart32 value) throws JED2KException {
        receiveCompressedData(value.beginOffset.longValue(), value.compressedLength.longValue(), value.bytesCount());
    }

    @Override
    public void onClientCompressedPart64(CompressedPart64 value) throws JED2KException {
        receiveCompressedData(value.beginOffset.longValue(), value.compressedLength.longValue(), value.bytesCount());
    }

    /**
     * prepare pending block according compressed block
     * prepare peer request
     * @param offset offset of data
     * @param compressedLength - length of compressed data in block
     * @param payloadSize - packet's bytes count
     * @throws JED2KException
     */
    void receiveCompressedData(long offset, long compressedLength, int payloadSize) throws JED2KException {
        assert header.isDefined();
        // taille compressée invalide : refuser
        if (compressedLength <= 0 || compressedLength > Constants.BLOCK_SIZE) {
            throw new JED2KException(ErrorCode.PEER_REQUEST_OVERFLOW);
        }
        PieceBlock b = PieceBlock.make(offset);
        PendingBlock pb = getDownloading(b);

        // we received compressed block - it will whole block delimited or not delimited to few requests
        // in first time correct pending block range to adopt it to compressed block parameters
        // operation will execute one time per block
        if (pb != null && !pb.compressed && pb.from == pb.begin && pb.dataLeft.size() == 1 && pb.dataLeft.get(0).left == pb.begin) {
            pb.compressed = true;
            pb.dataLeft.shrinkEnd(compressedLength);    // reduce block size here
            pb.packedSize = (int) compressedLength;
            log.trace("block shrinked to {}", compressedLength);
        }

        // packed bytes for a block that comes uncompressed: they have no place in it
        if (pb != null && !pb.compressed) {
            transferringData = true;
            recvReq = PeerRequest.mk_request(offset, offset + header.sizePacket() - payloadSize);
            recvPos = 0;
            recvReqCompressed = true;
            skipping = true;
            skipData();
            return;
        }

        // when pending block exists simply calculate offset as begin of remaining range
        long beginOffset = (pb != null)? pb.dataLeft.begin() : offset;
        long dataSize = header.sizePacket() - payloadSize;
        long endOffset = beginOffset + dataSize;
        log.trace("begin offset {} end offset {} data dataSize {}", beginOffset, endOffset, dataSize);

        // run calculated request
        receiveData(PeerRequest.mk_request(beginOffset, endOffset), true);
    }

    /**
     * start receiving of payload data
     * @param r received peer request will be set as current
     * @throws JED2KException
     */
    void receiveData(final PeerRequest r, final boolean compressed) throws JED2KException {
        //log.debug("{} receive data: {}", getEndpoint(), r);
        // requête hors bornes d'un bloc : rejet avant toute écriture dans le tampon
        if (r.length < 0 || r.inBlockOffset() + r.length > Constants.BLOCK_SIZE) {
            throw new JED2KException(ErrorCode.PEER_REQUEST_OVERFLOW);
        }
        transferringData = true;
        recvReq = r;
        recvPos = 0;
        recvReqCompressed = compressed;
        PieceBlock b = PieceBlock.mkBlock(r);

        // search for correspond pending block in downloading queue
        PendingBlock pb = getDownloading(b);

        if (pb == null) {
            log.warn("{} have no correspond block for request {}, skip data", getEndpoint(), r);
            skipData();
            return;
        }

        if (pb.buffer != null) placeBuffer(pb);
        onReceiveData();
    }

    /** The pending block's buffer, ready to receive the current request at its place. */
    private void placeBuffer(final PendingBlock pb) {
        pb.buffer.clear();
        pb.buffer.position((int)recvReq.inBlockOffset() + recvPos);
        pb.buffer.limit((int)(recvReq.inBlockOffset() + recvReq.length));
    }

    /** Waiting for a buffer is not the source's silence: it is not dropped for it. */
    void stillWaiting() { lastReceive = Time.currentTime(); }

    /**
     * receive data into skip data buffer and ignore it
     * when we read unexpected request completely send new request to remote peer
     * and continue reading cycle skippind unexpected data and awaiting requested data
     * hope it is not a problem when peer receives new request in the middle of sending data
     */
    void skipData() throws JED2KException {
        log.debug("{} skipData {} bytes", getEndpoint(), (int)recvReq.length - recvPos);
        try {
            ByteBuffer buffer = session.allocateSkipDataBufer();
            buffer.clear();
            buffer.limit((int)recvReq.length - recvPos);

            int n = readDecrypt(buffer);
            if (n == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);
            recvPos += n;
            log.trace("{} recvpos {} recvlen {}", getEndpoint(), recvPos, recvReq);
            statistics().receiveBytes(0, n);
            if (n != 0) lastReceive = Time.currentTime();

            if (recvPos < recvReq.length) {
                // request more data from socket
                doRead();
            } else {
                // check block completed
                // we completed receive data of current peer request actually it is not mean block completed
                // but turn off data transferring mode and try to request more blocks
                transferringData = false;
                skipping = false;
                requestBlocks();
            }
        }
        catch(IOException e) {
            log.warn("skipData i/o error {}", e.getMessage());
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        } catch (OutOfMemoryError e) {
            log.warn("skipData out of memory {}", e.getMessage());
            // throw no error code exception
            throw new JED2KException(ErrorCode.NO_ERROR);
        } catch (Exception e) {
            log.warn("skipData exception {}", e.getMessage());
            throw new JED2KException(ErrorCode.INTERNAL_ERROR);
        }
    }

    /**
     * call this method each time when OP_READ event on socket occurred and peer connection
     * in transferring data mode. It will continue reading data of current peer request
     * @throws JED2KException
     */
    void onReceiveData() throws JED2KException {

        assert recvReq != null;
        // search for correspond pending block
        PendingBlock pb = getDownloading(PieceBlock.mkBlock(recvReq));

        if (skipping) {
            skipData();
            return;
        }

        /**
         * check we have received block in our downloading queue
         * if we have no it skip data
         */
        if (pb == null) {
            log.warn("{} request {} has not correspond block in downloading queue, skip data", getEndpoint(), recvReq);
            skipData();
            return;
        }

        PieceBlock blockFinished = PieceBlock.mkBlock(recvReq);

        /**
         * if block already was downloaded(depends on piece picker politics) - skip data
         */
        if (transfer.getPicker().isBlockDownloaded(blockFinished)) {
            log.warn("{} request {} references to downloaded block {}, remove pending block and skip data", getEndpoint(), recvReq, blockFinished);
            downloadQueue.remove(pb);
            releaseBuffer(pb);
            skipData();
            return;
        }

        if (pb.buffer == null) {
            if (!session.hasPoolBuffer()) {
                // every buffer is in use: the source waits (TCP slows it down) instead of being lost
                pauseReading();
                session.waitForBuffer(this);
                return;
            }
            try {
                pb.buffer = session.allocatePoolBuffer();
            } catch (JED2KException e) {
                // VT-E4: the memory ran out before the limit: it waits for a buffer to come back, as above
                pauseReading();
                session.waitForBuffer(this);
                return;
            }
            // read again before its turn (a write turns reading back on): it has its buffer, it waits no more
            if (session.noLongerWaiting(this)) resumeReading();
            placeBuffer(pb);
        }

        try {
            int n = readDecrypt(pb.buffer);
            if (n == -1) throw new JED2KException(ErrorCode.END_OF_STREAM);
            assert n != -1;

            recvPos += n;
            if (n != 0) lastReceive = Time.currentTime();
            if (servedSince == 0) servedSince = lastReceive;
            statistics().receiveBytes(0, n);

            if (pb.buffer.remaining() == 0) {
                log.trace("{} received {} bytes for block {}, buffer is full, turn off transferring data"
                        , getEndpoint()
                        , pb.block
                        , recvPos);
                assert recvPos == recvReq.length;
                // turn off data transfer mode
                transferringData = false;

                if (completeBlock(pb)) {
                    log.debug("{} block {} completed, dataSize {}"
                            , getEndpoint()
                            , pb.block
                            , pb.dataSize);
                    // set position to zero - start reading from begin of buffer

                    assert pb.buffer.hasRemaining();
                    //assert(pb.buffer.remaining() == pb.dataSize);

                    boolean wasFinished = transfer.getPicker().isPieceFinished(recvReq.piece);
                    DownloadingPiece.Block kept = savedBlock(pb);
                    // its start could not be written, or the piece was started again meanwhile
                    boolean startLost = pb.from > pb.blockBegin && (kept == null || kept.saved() < pb.fromInBlock());
                    boolean wasDownloading = false;
                    if (startLost) {
                        transfer.getPicker().abortDownload(pb.block, getPeer(), pb.piece);
                    } else {
                        // a block from several sources has no single sender to blame (AICH)
                        Endpoint writer = pb.from == pb.blockBegin || getEndpoint().equals(kept.savedBy()) ? getEndpoint() : null;
                        wasDownloading = transfer.getPicker().markAsWriting(pb.block, writer);
                    }
                    downloadQueue.remove(pb);

                    // was downloading means block was in downdloading or none state
                    // possibly block was already written in end game mode and/or finished
                    // in that case no need to re-write block to disk and request getHash
                    if (wasDownloading) {
                        // add write task to executor and add future to transfer
                        asyncWrite(pb.block, pb.buffer, transfer, pb.fromInBlock());

                        // run async getHash calculation
                        if (transfer.getPicker().isPieceFinished(recvReq.piece) && !wasFinished) {
                            transfer.hashWhenRestored(pb.block.pieceIndex);
                        }
                    } else {
                        log.warn("{} block {} wasn't downloading, do not write"
                            , getEndpoint()
                            , pb.block);
                        // bloc non écrit : rendre le tampon au pool
                        releaseBuffer(pb);
                    }

                    // write block to disk here
                    // remove pending block from downloading queue
                    // check piece finished and run hashing
                    // check download queue empty and request new blocks
                    requestBlocks();
                    // a request already on its way: its data may be here already
                    if (!isDisconnecting()) doRead();
                    return;
                }
            }
            // we are interested in event when socket has bytes for read again
            doRead();
        } catch(IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        }
    }

    /**
     * if request is compressed - inflate it and create real(uncompressed range)
     * put inflated data back to the block's buffer
     * update range in pending block and check block is completed
     * @param pb pending block from downloading queue
     * @return true if block completely downloaded
     * @throws JED2KException
     */
    boolean completeBlock(final PendingBlock pb) throws JED2KException {
        assert recvReq != null;
        assert recvReq.length == recvPos;
        assert pb.buffer != null;

        // What was left of a compressed block when our turn ended may come after the next turn began, and
        // be taken for the start of the same block asked again: a start has the zlib header (VT-E20).
        if (recvReqCompressed && pb.compressed && pb.dataLeft.get(0).left == pb.begin && !zlibHeader(pb.buffer, pb.fromInBlock(), recvPos)) {
            log.debug("{} rest of a block of the turn before, skipped", getEndpoint());
            pb.startAgain();
            return false;
        }

        pb.dataLeft.sub(recvReq.range());

        // when we receive compressed part inflate it to temporary buffer and put it into receive buffer again
        if (pb.isCompleted()) {
            if (pb.compressed) {
                byte[] temp = session.allocateTemporaryInflateBuffer();
                Inflater inflater = session.inflater();
                inflater.setInput(pb.buffer.array(), pb.buffer.arrayOffset() + pb.fromInBlock(), pb.packedSize);
                int resultLength;
                try {
                    resultLength = inflater.inflate(temp);
                    log.trace("Compressed data dataSize {} uncompressed data dataSize {}", pb.packedSize, resultLength);
                } catch (DataFormatException e) {
                    throw new JED2KException(ErrorCode.INFLATE_ERROR);
                }
                // cut short: the end of the block would be what the buffer held before
                if (resultLength != pb.end - pb.from) throw new JED2KException(ErrorCode.INFLATE_ERROR);

                // write inflated data into receive buffer and prepare buffer for reading
                pb.buffer.clear();
                pb.buffer.position(pb.fromInBlock());
                pb.buffer.put(temp, 0, resultLength);
                pb.buffer.flip();
            }
            else {
                // prepare buffer for reading
                pb.buffer.clear();
                pb.buffer.limit((int)pb.dataSize);
            }

            return true;
        }

        return false;
    }

    /** Two bytes: the method (8, deflate), and a pair that divides by 31 (RFC 1950). */
    static boolean zlibHeader(ByteBuffer b, int at, int length) {
        if ((b.get(at) & 0x0F) != 8) return false;
        return length < 2 || (((b.get(at) & 0xFF) << 8) | (b.get(at + 1) & 0xFF)) % 31 == 0;
    }

    public PeerSpeed speed() {
        if (transfer != null) {
            long downloadRate = statistics().downloadPayloadRate();
            long transferDownloadRate = transfer.statistics().downloadPayloadRate();
            log.debug("peer {} download rate {} transfer download rate {}"
                    , peerInfo, downloadRate, transferDownloadRate);

            if (downloadRate > 512 && downloadRate > transferDownloadRate / 16)
                speed = PeerSpeed.FAST;
            else if (downloadRate > 4096 && downloadRate > transferDownloadRate / 64)
                speed = PeerSpeed.MEDIUM;
            else if (downloadRate < transferDownloadRate / 15 && speed == PeerSpeed.FAST)
                speed = PeerSpeed.MEDIUM;
            else
                speed = PeerSpeed.SLOW;

            log.debug("result speed {}", speed.name());
        }

        return this.speed;
    }

    public Peer getPeer() {
        return peerInfo;
    }

    void setPeer(Peer peer) {
        peerInfo = peer;
    }

    public boolean isFailed() {
        return failed;
    }

    /** ED-99: the parts this client is asked for now, in the order of the file (under the session lock). */
    int[] askedParts() {
        java.util.TreeSet<Integer> parts = new java.util.TreeSet<Integer>();
        for (PendingBlock pb: downloadQueue) parts.add(pb.block.pieceIndex);
        int[] res = new int[parts.size()];
        int i = 0;
        for (int p: parts) res[i++] = p;
        return res;
    }

    public boolean isRequesting(PieceBlock b) {
        for(PendingBlock pb: downloadQueue) {
            if (pb.block.compareTo(b) == 0) return true;
        }

        return false;
    }

    PendingBlock getDownloading(final PieceBlock b) {
        for(final PendingBlock pb: downloadQueue) {
            if (pb.compareTo(b) == 0) return pb;
        }

        return null;
    }

    private final long openedAt = Time.currentTime();
    /** Its rate while it had blocks to send: once idle, the measured one falls to nothing. */
    private long busyRate = 0;

    /** Bytes per second this source gives when it is asked for something. */
    long usualRate() { return Math.max(busyRate, downloadQueue.isEmpty() ? 0 : statistics().downloadPayloadRate()); }

    /** How long it has had nothing to send us (0: it is busy). */
    long idleFor() { return idleSince == 0 ? 0 : Time.currentTime() - idleSince; }

    /** When this source began to send in this turn (0: not yet). */
    private long servedSince = 0;
    /** Since when it has nothing to send us, while the file still lacks parts it has (0: it is busy). */
    private long idleSince = 0;
    /** VT-E21: how long it is kept then. The blocks others hold may come back, or need a faster source. */
    static final long IDLE_KEPT = Time.seconds(30);

    /**
     * VT-E2: how many blocks wait at this source, by its speed. As eMule 0.70 (DownloadClient.cpp,
     * CreateBlockRequests): 3, more for a fast one that would sit idle for a round trip, fewer for a
     * slow one that would hold for minutes blocks others can send, and never more than 9. Unlike eMule,
     * which goes from 3 to 9 between 75 and 150 KB/s, no more than one second of data ahead: measured with
     * 40 sources of 256 KB/s, blocks asked too early made the end of the file last a second longer.
     */
    public static int requestDepth(long bytesPerSecond, boolean known) {
        if (known && bytesPerSecond < 4 * 1024) return 1;
        if (known && bytesPerSecond < 9 * 1024) return 2;
        return (int) Math.max(Constants.REQUEST_QUEUE_SIZE, Math.min(MAX_DEPTH, bytesPerSecond / Constants.BLOCK_SIZE + 2));
    }

    static final int MAX_DEPTH = 9;

    private int requestDepth() {
        // the rate is a mean over 5 s: a source that starts looks slow
        boolean known = servedSince != 0 && Time.currentTime() - servedSince > Time.seconds(10);
        return requestDepth(statistics().downloadPayloadRate(), known);
    }

    /**
     * Request new blocks from associated transfer's picker, up to {@link #requestDepth} waiting at this
     * source: a new one is asked for as each comes. Asked only once all had come, the source sat
     * idle for a round trip (and our own turn) every 570 KB.
     */
    void requestBlocks() {
        if (transfer == null || !transfer.hasPicker() || transferringData || turnOver) return;
        final int depth = requestDepth();
        if (downloadQueue.size() >= depth) return;
        LinkedList<PieceBlock> blocks = new LinkedList<PieceBlock>();
        PiecePicker picker = transfer.getPicker();
        picker.ics = session.settings.ics;
        picker.pickPieces(blocks, depth - downloadQueue.size(), getPeer(), speed(), remotePieces);
        // every block is in the queue before anything is written: a write may fail, and close this
        // connection at once, which gives back the blocks of the queue only
        final Hash hash = transfer.getHash();
        LinkedList<RequestParts64> requests = new LinkedList<RequestParts64>();

        while(!blocks.isEmpty()) {
            PieceBlock b = blocks.poll();
            DownloadingPiece piece = picker.getDownloadingPiece(b.pieceIndex);
            PendingBlock pending = new PendingBlock(b, transfer.size(), piece.blocks[b.pieceBlock].saved());
            pending.piece = piece;
            downloadQueue.add(pending);
            // three ranges at most in one packet
            if (requests.isEmpty() || requests.getLast().isFool()) requests.add(new RequestParts64(hash));
            requests.getLast().append(pending.range());
        }

        log.debug("request blocks completed, download queue dataSize {}", downloadQueue.size());
        if (!requests.isEmpty()) {
            idleSince = 0;
            // write() does nothing on a closed connection
            for (RequestParts64 r : requests) write(r);
        }
        else if (downloadQueue.isEmpty()) {
            long now = Time.currentTime();
            if (idleSince == 0) idleSince = now;
            boolean useless = !picker.hasNeededPieces(remotePieces);
            if (!useless && now - idleSince < IDLE_KEPT) return;
            // called again within ten seconds before, again and again: eMule bans for asking a file so often.
            // It was asked when this connection opened. (Useless: the next file status decides, AICH may need it.)
            Peer peer = useless ? null : transfer.listedPeer(this);
            if (peer != null) peer.setNextConnection(Math.max(now, openedAt + QueuedSources.MIN_REQUEST));
            close(ErrorCode.NO_ERROR);
        }
    }

    /** The block of the picker [pb] was asked for, null when its piece was started again since (#152). */
    private DownloadingPiece.Block savedBlock(final PendingBlock pb) {
        DownloadingPiece dp = transfer.getPicker().getDownloadingPiece(pb.block.pieceIndex);
        return dp != null && dp == pb.piece ? dp.blocks[pb.block.pieceBlock] : null;
    }

    /** End, in the file, of what came of [pb] without a hole. */
    private long receivedUpTo(final PendingBlock pb) {
        if (pb.dataLeft.empty()) return pb.end;
        long upTo = pb.dataLeft.get(0).left;
        if (transferringData && !skipping && recvReq != null && PieceBlock.mkBlock(recvReq).equals(pb.block)) {
            long begin = recvReq.range().left;
            if (begin <= upTo) upTo = Math.max(upTo, begin + recvPos);
        }
        return upTo;
    }

    /**
     * Puts in the file what came of [pb], at least [min] bytes, and hands its buffer over with it. The
     * bytes the file has already are not written again. False when there is nothing to keep.
     */
    private boolean savePart(final PendingBlock pb, int min) {
        if (pb.buffer == null || pb.compressed || !transfer.canSaveParts()) return false;
        long upTo = receivedUpTo(pb);
        if (upTo - pb.from < min || upTo >= pb.end) return false;
        DownloadingPiece.Block b = savedBlock(pb);
        if (b == null || !b.isRequested() || b.saved() < pb.fromInBlock()) return false;
        int to = (int) (upTo - pb.blockBegin);
        if (to > b.saved()) {
            pb.buffer.clear();
            pb.buffer.position(pb.fromInBlock());
            pb.buffer.limit(to);
            b.save(pb.fromInBlock(), to, getEndpoint());
            session.writePart(new AsyncWritePart(pb.block, pb.piece, pb.buffer, transfer));
            pb.buffer = null;
        } else {
            releaseBuffer(pb);
        }
        pb.from = upTo;
        return true;
    }

    /**
     * VT-E5: others wait for a buffer. Nothing comes from this source right now: what it sent goes to
     * the file, and it takes a buffer again, in turn, with its next bytes. Returns the buffers given.
     */
    int lendBuffers(long now) {
        long quiet = now - lastReceive;
        if (quiet < 100 || transfer == null || !transfer.hasPicker()) return 0;
        int given = 0;
        for (java.util.Iterator<PendingBlock> it = downloadQueue.iterator(); it.hasNext(); ) {
            PendingBlock pb = it.next();
            // another source sent it whole meanwhile, or its piece was started again: nothing to keep
            DownloadingPiece.Block b = savedBlock(pb);
            if (pb.buffer != null && (b == null || !b.isRequested())) {
                // what may still come of it is skipped
                releaseBuffer(pb);
                it.remove();
                given++;
                continue;
            }
            // blocks received with a hole are left alone
            if (pb.buffer == null || pb.dataLeft.size() != 1) continue;
            if (transferringData && recvReq.range().left > pb.dataLeft.get(0).left && PieceBlock.mkBlock(recvReq).equals(pb.block)) continue;
            if (savePart(pb, quiet > Time.seconds(3) ? 1 : 8 * 1024)) given++;
        }
        return given;
    }

    // rend le tampon du bloc au pool de la session
    private void releaseBuffer(final PendingBlock pb) {
        if (pb.buffer != null) {
            pb.buffer.clear();
            session.getBufferPool().deallocate(pb.buffer, Time.currentTime());
            pb.buffer = null;
        }
    }

    void abortAllRequests() {
        if (transfer != null && transfer.hasPicker()) {
            PiecePicker picker = transfer.getPicker();
            while(!downloadQueue.isEmpty()) {
                PendingBlock pb = downloadQueue.poll();
                // VT-E22: what came of it is kept, the next source asked sends only the rest
                savePart(pb, 1024);
                picker.abortDownload(pb.block, getPeer(), pb.piece);
                if (pb.buffer != null) {
                    pb.buffer.clear();
                    session.getBufferPool().deallocate(pb.buffer, Time.currentTime());
                }
            }
        }
        else {
            downloadQueue.clear();
        }
    }

    BitField getRemotePieces() {
        return remotePieces;
    }

    public BitField remotePiecesOrNull() { return remotePieces; }

    /**
     * submit task to executor service to async write block to disk
     * and return future
     * @param b completed block
     * @param buffer data buffer
     * @param t actual transfer
     * @return future of result for async operation
     */
    void asyncWrite(final PieceBlock b, final ByteBuffer buffer, final Transfer t, int from) {
        transfer.getPicker().markAsWriting(b);
        session.submitDiskTask(new AsyncWrite(b, buffer, t, from));
    }

    /**
     *
     * @return information about remote peer
     */
    public final PeerInfo getInfo() {
        PeerInfo i = new PeerInfo();
        i.setDownloadPayload(statistics().totalPayloadDownload());
        i.setDownloadProtocol(statistics().totalProtocolDownload());
        i.setDownloadSpeed((int)statistics().downloadRate());
        i.setPayloadDownloadSpeed((int)statistics().downloadPayloadRate());
        i.setRemotePieces(remotePieces);
        i.setFailCount((getPeer()!=null)?getPeer().getFailCount():0);
        i.setModName(remotePeerInfo.modName);
        i.setVersion(remotePeerInfo.version);
        i.setModVersion(remotePeerInfo.modNumber);
        i.setEndpoint(getEndpoint());
        i.setStrModVersion(remotePeerInfo.modVersion);
        i.setSourceFlag((getPeer()!=null)?getPeer().getSourceFlag():0);
        return i;
    }

    /**
     * setup transfer in connection
     * @param t transfer
     */
    public void setTransfer(final Transfer t) {
        assert transfer == null;
        assert t != null;
        transfer = t;
        // what was asked for the previous transfer is not this one's
        sxInRequest = false;
        legacyHashSet = false;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        sb.append(getEndpoint()).append(" ").append(getPeer()!=null?getPeer().toString():"null");
        switch(speed()) {
            case SLOW:
                sb.append(" SLOW ");
                break;
            case MEDIUM:
                sb.append(" MEDIUM ");
                break;
            case FAST:
                sb.append(" FAST ");
                break;
            default:
                sb.append(" ? ");
                break;
        }
        return sb.toString();
    }
}
