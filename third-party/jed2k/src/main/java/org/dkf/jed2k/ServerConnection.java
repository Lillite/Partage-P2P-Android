package org.dkf.jed2k;

import org.dkf.jed2k.alert.*;
import org.dkf.jed2k.exception.BaseErrorCode;
import org.dkf.jed2k.exception.ErrorCode;
import org.dkf.jed2k.exception.JED2KException;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.SearchEntry;
import org.dkf.jed2k.protocol.Serializable;
import org.dkf.jed2k.protocol.client.*;
import org.dkf.jed2k.protocol.server.*;
import org.dkf.jed2k.protocol.server.PacketCombiner;
import org.dkf.jed2k.protocol.server.search.SearchMore;
import org.dkf.jed2k.protocol.server.search.SearchRequest;
import org.dkf.jed2k.protocol.server.search.SearchResult;
import org.dkf.jed2k.protocol.tag.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.util.LinkedList;
import java.util.ArrayList;
import java.util.List;

import static org.dkf.jed2k.exception.ErrorCode.INTERNAL_ERROR;
import static org.dkf.jed2k.protocol.tag.Tag.tag;

public class ServerConnection extends Connection {
    private static Logger log = LoggerFactory.getLogger(ServerConnection.class);
    private long lastPingTime = Time.currentTime();
    /** Last OP_GETSERVERLIST sent as a probe on this link, 0 before the first. */
    private long lastProbeTime = 0;
    /**
     * Last answer to a probe: list, status or info (servers answer the list request with their
     * status). One may come unasked, hence [TRUST_STREAK] answers in a row before trusting.
     */
    private long lastAnswerTime = 0;
    /** The outcome of the last probe is known (answered, or missed while still learning). */
    private boolean probeSettled = true;
    /** Probes answered in a row while learning whether this server answers them. */
    private int listStreak = 0;
    /** Still learning: probes go out each quiet interval until a miss or [TRUST_STREAK] answers. */
    private boolean learning = true;
    /** The server answered [TRUST_STREAK] probes in a row: only then can its silence end the link. */
    private boolean answersProbes = false;
    /** Probes left unanswered in a row by a trusted server: the link is cut at the second one only. */
    private int missedProbes = 0;
    /** Answers in a row needed before a server's silence counts (a server may answer the list once). */
    static final int TRUST_STREAK = 3;
    private boolean handshakeCompleted = false;

    /**
     * special identifier for server connection
     * will be added to each server alert
     */
    private final String identifier;

    private final InetSocketAddress address;

    /**
     * The primary connection gives the session its client ID and serves searches.
     * Secondary ones (several servers at once) only log in, ask for sources and
     * relay callbacks; their ID is kept here and never replaces the session's.
     */
    private final boolean primary;
    private int clientId = 0;
    private int tcpFlags = 0;

    private ServerConnection(String identifier
            , InetSocketAddress address
            , ByteBuffer incomingBuffer
            , ByteBuffer outgoingBuffer
            , PacketCombiner packetCombiner
            , Session session
            , boolean primary) throws IOException {
        super(incomingBuffer, outgoingBuffer, packetCombiner, session);
        this.identifier = identifier;
        this.address = address;
        this.primary = primary;
        // CX-41: keep-alive on the server link, set before the connection opens
        try {
            socket.setOption(java.net.StandardSocketOptions.SO_KEEPALIVE, session.settings.serverKeepAlive);
        } catch (java.io.IOException | UnsupportedOperationException e) {
            log.debug("keep-alive not set: {}", e.getMessage());
        }
    }

    public static ServerConnection makeConnection(String identifier
            , InetSocketAddress address
            , Session ses) throws JED2KException {
        return makeConnection(identifier, address, ses, true);
    }

    public static ServerConnection makeConnection(String identifier
            , InetSocketAddress address
            , Session ses
            , boolean primary) throws JED2KException {
        // avoid npe when null address(???) passed to connection
        if (address == null) throw new JED2KException(INTERNAL_ERROR);

        try {
            ByteBuffer ibuff = ByteBuffer.allocate(1024);
            ByteBuffer obuff = ByteBuffer.allocate(1048);
            return  new ServerConnection(identifier, address, ibuff, obuff, new PacketCombiner(), ses, primary);
        } catch(ClosedChannelException e) {
            throw new JED2KException(ErrorCode.CHANNEL_CLOSED);
        } catch(IOException e) {
            throw new JED2KException(ErrorCode.IO_EXCEPTION);
        }
    }

    public void search(final SearchRequest sr) {
        write(sr);
    }
    public void searchMore() {
        write(new SearchMore());
    }

    private Serializable hello() throws JED2KException {
        LoginRequest login = new LoginRequest();
        int version = 0x3c;
        int capability = LoginRequest.CAPABLE_AUXPORT
                | LoginRequest.CAPABLE_NEWTAGS
                | LoginRequest.CAPABLE_UNICODE
                | LoginRequest.CAPABLE_LARGEFILES
                | LoginRequest.CAPABLE_ZLIB;
        // protocol obfuscation (SRVCAP_SUPPORTCRYPT / REQUESTCRYPT / REQUIRECRYPT)
        int crypt = session.obfuscationMode;
        if (crypt >= 1) capability |= 0x200;
        if (crypt >= 2) capability |= 0x400;
        if (crypt >= 3) capability |= 0x800;

        int versionClient = (LoginRequest.JED2K_VERSION_MAJOR << 24) | (LoginRequest.JED2K_VERSION_MINOR << 17) | (LoginRequest.JED2K_VERSION_TINY << 10) | (1 << 7);

        login.hash = session.settings.userAgent;
        login.point.setIP(0);
        login.point.setPort((short)session.getAdvertisedPort());

        // LowID to LowID through the server (Lugdunum 0x1000 + ed2k-server's extension 0x100000),
        // announced only when the application can punch: the server then wakes us for requesters.
        final ServerNatTHook natt = session.serverNatT;
        final int udpPort = natt == null ? 0 : natt.clientUdpPort();
        if (udpPort > 0) capability |= SRVCAP_NATTRAVERSAL | SRVCAP_HOLEPUNCH_EXT;
        login.properties.add(tag(Tag.CT_VERSION, null, version));
        login.properties.add(tag(Tag.CT_SERVER_FLAGS, null, capability));
        login.properties.add(tag(Tag.CT_NAME, null, session.settings.clientName));
        login.properties.add(tag(Tag.CT_EMULE_VERSION, null, versionClient));
        if (udpPort > 0) login.properties.add(tag(Tag.CT_EMULE_UDPPORTS, null, ((udpPort & 0xFFFF) << 16) | (udpPort & 0xFFFF)));
        // eMule Qt's IPv6 extension: our public IPv6 (old tag format, as every login tag), so the
        // server can probe it, publish us as an IPv6 source and give us its IPv6 sources inline
        final ServerIpv6Hook v6 = session.serverIpv6;
        final byte[] ours = v6 == null ? null : v6.loginAddress();
        if (ours != null && ours.length == 16) login.properties.add(tag(CT_MOD_IP_V6, null, Hash.fromBytes(ours)));
        log.debug("login {}\nVERSION {} SERVER_FLAGS {} EMULE_VERSION {}"
                , login
                , version
                , capability
                , versionClient);

        return login;
    }

    public void connect() throws JED2KException {
        log.debug("connect to server {}", new Endpoint(address));
        super.connect(address);
    }

    @Override
    public void connect(InetSocketAddress address) throws JED2KException {
        throw new RuntimeException("generic connect call from server connection");
    }

    @Override
    public void onServerIdChange(IdChange value) throws JED2KException {
        log.debug("server id changed to {}", value);
        // the intervals count from the login, not from the connection attempt
        if (!handshakeCompleted) lastPingTime = Time.currentTime();
        clientId = value.clientId;
        tcpFlags = value.tcpFlags;
        if (primary) {
            session.clientId = value.clientId;
            session.tcpFlags = value.tcpFlags;
            session.auxPort = value.auxPort;
        }
        boolean first = !handshakeCompleted;
        handshakeCompleted = true;
        session.pushAlert(new ServerIdAlert(identifier, value.clientId));
        final ServerNatTHook natt = session.serverNatT;
        if (natt != null) natt.onLogin(this, value.clientId, value.tcpFlags, value.seenTcpPort != 0);
        if (first) {
            for(final Transfer t: session.transfers.values()) t.requestSourcesFrom(this);
        }
    }

    @Override
    public void onServerInfo(ServerInfo value) throws JED2KException {
        log.debug("server info {}", value);
        lastAnswerTime = Time.currentTime();
        session.pushAlert(new ServerInfoAlert(identifier, value));
        final ServerNatTHook natt = session.serverNatT;
        if (natt != null) {
            byte[] token = null;
            boolean proof = false;
            for (final Tag t : value.properties) {
                try {
                    if (t.getId() == ST_NATT_TOKEN && t.isHashTag()) token = t.hashValue().getValue();
                    else if (t.getId() == ST_NATT_PROOF && t.isNumberTag()) proof = t.asIntValue() == 1;
                } catch (JED2KException e) {
                    log.debug("server ident tag {} unreadable", t);
                }
            }
            natt.onServerIdent(this, token, proof);
        }
        final ServerIpv6Hook v6 = session.serverIpv6;
        if (v6 != null) {
            int status = -1, callback = -1;
            byte[] serverIp = null, serverIpAlt = null, yourIp = null;
            for (final Tag t : value.properties) {
                try {
                    final byte id = t.getId();
                    if (id == ST_IPV6_STATUS && t.isNumberTag()) status = t.asIntValue() & 0xFF;
                    else if (id == ST_IPV6_CALLBACK && t.isNumberTag()) callback = t.asIntValue() & 0xFF;
                    else if (id == CT_MOD_SVR_IP_V6 && t.isHashTag()) serverIp = t.hashValue().getValue();
                    else if (id == CT_MOD_IP_V6 && t.isHashTag()) serverIpAlt = t.hashValue().getValue();
                    else if (id == CT_MOD_YOUR_IP && t.isHashTag()) yourIp = t.hashValue().getValue();
                } catch (JED2KException e) {
                    log.debug("server ident tag {} unreadable", t);
                }
            }
            v6.onIdent(this, status, callback, serverIp != null ? serverIp : serverIpAlt, yourIp);
        }
    }

    @Override
    public void onUnknownPacket(org.dkf.jed2k.protocol.UnknownPacket value) throws JED2KException {
        final ServerNatTHook natt = session.serverNatT;
        if (value.protocol != (byte) 0xE3 || value.payload == null) return;
        final ServerIpv6Hook v6 = session.serverIpv6;
        if (value.opcode == OP_CALLBACKREQUESTED_IPV6 && v6 != null && value.payload.length >= 18) {
            final ByteBuffer b = ByteBuffer.wrap(value.payload).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            final byte[] a = new byte[16];
            b.get(a);
            final int port = b.getShort() & 0xFFFF;
            int crypt = 0;
            byte[] hash = null;
            if (b.remaining() >= 17) {
                crypt = b.get() & 0xFF;
                hash = new byte[16];
                b.get(hash);
            }
            v6.onCallback(this, new Ipv6Source(a, port, crypt, hash));
            return;
        }
        if (natt == null) return;
        if (value.opcode == OP_NATT_WAKE || value.opcode == OP_HOLEPUNCH_INFO || value.opcode == OP_HOLEPUNCH_FAIL) {
            natt.onServerPacket(this, value.opcode, value.payload);
        }
    }

    @Override
    public void onServerList(ServerList value) throws JED2KException {
        log.debug("server list {}", value);
        lastAnswerTime = Time.currentTime();
        final List<Endpoint> v4 = value.getList() != null ? new ArrayList<Endpoint>(value.getList()) : new ArrayList<Endpoint>();
        if (!v4.isEmpty() || !value.ipv6.isEmpty()) {
            session.pushAlert(new ServerListAlert(identifier, v4, new ArrayList<>(value.ipv6)));
        }
    }

    @Override
    public void onServerMessage(Message value) throws JED2KException {
        log.debug("server message {}", value);
        session.pushAlert(new ServerMessageAlert(identifier, value.asString()));
    }

    @Override
    public void onServerStatus(Status value) throws JED2KException {
        log.debug("server status {}", value);
        lastAnswerTime = Time.currentTime();
        session.pushAlert(new ServerStatusAlert(identifier, value.filesCount, value.usersCount));
    }

    @Override
    public void onSearchResult(SearchResult value) throws JED2KException {
        // transform server's search result to common
        List<SearchEntry> entries = new LinkedList<>();
        if (value.getResults().getList() != null) {
            for (final SharedFileEntry entry : value.getResults().getList()) {
                entries.add(entry);
            }
        }

        session.pushAlert(new SearchResultAlert(entries, value.hasMoreResults(), identifier));
    }

    @Override
    public void onClientHello(Hello value) throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientHelloAnswer(HelloAnswer value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientExtHello(ExtHello value) throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientExtHelloAnswer(ExtHelloAnswer value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    protected void onConnect() throws JED2KException {
        write(hello());
    }

    @Override
    protected void onDisconnect(BaseErrorCode ec) {
        handshakeCompleted = false;
        final ServerNatTHook natt = session.serverNatT;
        if (natt != null) natt.onClosed(this);
        final ServerIpv6Hook v6hook = session.serverIpv6;
        if (v6hook != null) v6hook.onClosed(this);
        if (!primary) {
            session.onSecondaryServerClosed(this);
            session.pushAlert(new ServerConectionClosed(identifier, ec));
            return;
        }
        // remove server connection from session
        session.clientId = 0;
        session.tcpFlags = 0;
        session.auxPort = 0;
        session.onServerConnectionClosed(this, ec);
        session.pushAlert(new ServerConectionClosed(identifier, ec));
    }

    @Override
    protected void write(Serializable packet) {
        super.write(packet);
    }

    @Override
    public void onClientFileRequest(FileRequest value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientFileAnswer(FileAnswer value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientFileStatusRequest(FileStatusRequest value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientFileStatusAnswer(FileStatusAnswer value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientHashSetRequest(HashSetRequest value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientHashSetAnswer(HashSetAnswer value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientNoFileStatus(NoFileStatus value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientOutOfParts(OutOfParts value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onAcceptUpload(AcceptUpload value) throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onQueueRanking(QueueRanking value) throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onFoundFileSourcesObfu(FoundFileSourcesObfu value) throws JED2KException {
        Transfer transfer = session.transfers.get(value.hash);
        if (transfer == null) return;
        ipv6Sources(value.hash, value.ipv6);
        for (FoundFileSourcesObfu.Source src : value.sources) {
            Endpoint endpoint = src.endpoint;
            if (Utils.isLowId(endpoint.getIP())) {
                if (!Utils.isLowId(clientId) && !session.callbacks.containsKey(endpoint.getIP())) {
                    sendCallbackRequest(endpoint.getIP());
                    session.callbacks.put(endpoint.getIP(), value.hash);
                } else {
                    lowToLow(endpoint.getIP(), value.hash);
                }
            } else {
                transfer.addPeer(endpoint, PeerInfo.SERVER, src.userHash, src.cryptOptions);
            }
        }
    }

    @Override
    public void onFoundFileSources(FoundFileSources value)
            throws JED2KException {
        Transfer transfer = session.transfers.get(value.hash);
        if (transfer != null) {
            ipv6Sources(value.hash, value.ipv6);
            log.debug("onFoundSources {}", value.sources.size());
            log.debug("session: {}", Utils.isLowId(session.clientId)?"LOW":"HI");
            for(final Endpoint endpoint: value.sources) {
                if (Utils.isLowId(endpoint.getIP())) {
                    log.debug("Low ID endpoint detected {}", endpoint);
                    // a callback goes through the server that knows the low ID client: this one
                    if (!Utils.isLowId(clientId) && !session.callbacks.containsKey(endpoint.getIP())) {
                        log.debug("send callback request to {} for hash {}", endpoint, value.hash);
                        sendCallbackRequest(endpoint.getIP());
                        session.callbacks.put(endpoint.getIP(), value.hash);
                    } else {
                        lowToLow(endpoint.getIP(), value.hash);
                    }
                } else {
                    log.debug("to getHash {} added endpoint {}", value.hash, endpoint);
                    try {
                        transfer.addPeer(endpoint, PeerInfo.SERVER);
                    } catch(JED2KException e) {
                        // logged above or harmless: no stack trace on stderr (logcat noise)
                        break;
                    }
                }
            }
        }
    }

    @Override
    public void onCallbackRequestFailed(CallbackRequestFailed value) throws JED2KException {
        log.debug("callback request failed target {} reason {}", value.target, value.reason);
        final ServerIpv6Hook v6 = session.serverIpv6;
        if (v6 != null) v6.onCallbackFailed(this, value.target, value.reason);
    }

    @Override
    public void onCallbackRequestIncoming(CallbackRequestIncoming value) throws JED2KException {
        // A high ID client wants something from us (we are low ID here): connect to it, as eMule
        // does (ServerSocket.cpp, OP_CALLBACKREQUESTED), obfuscated when it gave its user hash.
        log.debug("incoming callback request {}", value.point);
        if (!session.acceptServerCallback(value.point)) return;
        final boolean crypt = value.userHash != null && session.obfuscationMode > 0
                && (value.cryptOptions & 0x01) != 0;
        session.connectForUpload(value.point, crypt ? value.userHash : null);
    }

    @Override
    public void onClientSendingPart32(SendingPart32 value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientSendingPart64(SendingPart64 value)
            throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientCompressedPart32(CompressedPart32 value) throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    public void onClientCompressedPart64(CompressedPart64 value) throws JED2KException {
        throw new JED2KException(ErrorCode.SERVER_CONN_UNSUPPORTED_PACKET);
    }

    @Override
    void secondTick(long currentSessionTime) {
        super.secondTick(currentSessionTime);
        final ServerNatTHook natt = session.serverNatT;
        if (natt != null && handshakeCompleted) natt.onTick(this, Time.currentTime());
        final ServerIpv6Hook v6hook = session.serverIpv6;
        if (v6hook != null && handshakeCompleted) v6hook.onTick(this, Time.currentTime());

        if (session.settings.serverPingTimeout > 0) {
            // server ping enabled + server connection timeout verification
            long currentTime = Time.currentTime();
            settleProbe(currentTime, session.settings.serverPingTimeout * 1000L);
            if (answersProbes && lastReceive > lastProbeTime) missedProbes = 0;
            if (answersProbes && linkTimedOut(currentTime, lastReceive, lastProbeTime, session.settings.serverPingTimeout)) {
                // a server may skip one answer (busy, rate limit): one more probe before the cut
                if (++missedProbes >= 2) {
                    log.info("server connection timeout");
                    close(ErrorCode.CONNECTION_TIMEOUT);
                } else {
                    lastPingTime = currentTime;
                    probe(currentTime);
                }
            } else if (currentTime - lastPingTime > session.settings.serverPingTimeout*1000) {
                lastPingTime = currentTime;
                if (sendsProbe(lastProbeTime, answersProbes || (learning && probeSettled), currentTime - lastReceive, session.settings.serverPingTimeout)) {
                    log.debug("send ping message to server");
                    probe(currentTime);
                } else {
                    keepAlive();
                }
            }
        }
    }

    /**
     * CX-41, ticket #268: the link is dead when the server stays silent for 1.5 ping intervals AND
     * a ping we sent is still unanswered after half an interval (2 s at least). Silence alone is not
     * enough: pings leave on one-second ticks, so the next one can go out just after 1.5 intervals
     * of silence, and the link was cut before the ping that would have kept it.
     */
    public static boolean linkTimedOut(long now, long lastReceive, long lastPing, long intervalSeconds) {
        if (lastPing <= 0) return false;
        if (intervalSeconds <= 0) return false;
        final long interval = intervalSeconds * 1000;
        final boolean silent = now - lastReceive > interval * 3 / 2;
        final boolean pingUnanswered = lastReceive < lastPing && now - lastPing > Math.max(interval / 2, 2000);
        return silent && pingUnanswered;
    }

    /**
     * Ticket of the 26 Dec. (coupures « Serveur eMule perdu »): OP_GETSERVERLIST is no keep-alive,
     * a server may answer it once or never. While learning, it goes out each quiet interval until
     * the server misses one or answers [TRUST_STREAK] in a row; then only to a server that did,
     * and only when the link has been quiet a whole interval (a check, not a flood). Every other tick sends aMule's keep-alive (an empty OP_OFFERFILES, no
     * answer expected), and a server that never answers is never cut for its silence.
     */
    public static boolean sendsProbe(long lastProbe, boolean answersProbes, long silenceMs, long intervalSeconds) {
        if (lastProbe <= 0) return true;
        return answersProbes && silenceMs >= intervalSeconds * 1000;
    }

    private void probe(long now) {
        lastProbeTime = now;
        probeSettled = false;
        write(new GetList());
    }

    /**
     * The last probe was answered (a server list after it), or, while learning, left unanswered a
     * whole interval: then this server is one that answers the list once or never, and it gets
     * aMule's keep-alive only. A trusted server's misses are counted by the timeout check instead.
     */
    private void settleProbe(long now, long intervalMs) {
        if (probeSettled || lastProbeTime <= 0) return;
        if (lastAnswerTime >= lastProbeTime) {
            probeSettled = true;
            missedProbes = 0;
            if (learning && ++listStreak >= TRUST_STREAK) { learning = false; answersProbes = true; }
        } else if (learning && now - lastProbeTime > intervalMs) {
            probeSettled = true;
            learning = false;
            listStreak = 0;
        }
    }

    /** aMule's keep-alive of the server link (CServerConnect::KeepConnectionAlive): no files offered. */
    private void keepAlive() {
        if (!handshakeCompleted) return;
        final ByteBuffer packet = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        packet.putInt(0);
        write(new org.dkf.jed2k.protocol.RawPacket((byte) 0xE3, (byte) 0x15, packet.array()));
        log.debug("keep-alive to {}", identifier);
    }

    @Override
    Endpoint getEndpoint() {
        // actually we have server ip/port but currently I no need them for debug purposes
        return new Endpoint();
    }

    void sendFileSourcesRequest(final Hash h, final long size) {
        long hi = size >>> 32;
        long lo = size & 0xFFFFFFFF;
        // Servers with the obfuscation flag answer this one with crypt options and user hashes.
        if ((tcpFlags & SRV_TCPFLG_TCPOBFUSCATION) != 0 && session.obfuscationMode > 0) {
            write(new GetFileSourcesObfu(h, (int)hi, (int)lo));
        } else {
            write(new GetFileSources(h, (int)hi, (int)lo));
        }
    }

    /** We have a high ID on this server (a callback through it is possible). */
    boolean isHighId() { return clientId != 0 && !Utils.isLowId(clientId); }

    /** The server's address as an eD2k endpoint (null before connecting). */
    Endpoint serverEndpoint() {
        InetSocketAddress a = getAddress();
        // an IPv6 server has no eD2k (IPv4) endpoint: nothing to compare with source exchange
        return a == null || !(a.getAddress() instanceof java.net.Inet4Address) ? null : Endpoint.fromInet(a);
    }

    /** LowID source on this server while we are LowID too: the application may have it punch. */
    boolean lowToLow(final int lowId, final Hash file) {
        if (!Utils.isLowId(clientId) || clientId == 0) return false;
        // the IPv6 callback first (eMule Qt §4.5: tried before the NAT rendezvous)
        final ServerIpv6Hook v6 = session.serverIpv6;
        if (v6 != null && v6.lowToLow(this, lowId, file)) return true;
        final ServerNatTHook natt = session.serverNatT;
        return natt != null && natt.lowToLow(this, lowId, file);
    }

    private void ipv6Sources(final Hash file, final List<Ipv6Source> list) {
        final ServerIpv6Hook v6 = session.serverIpv6;
        if (v6 != null && !list.isEmpty()) v6.onSources(this, file, list);
    }

    /** The server's TCP flags from OP_IDCHANGE. */
    public int getTcpFlags() { return tcpFlags; }

    /** Writes a raw server packet (protocol 0xE3), e.g. OP_LOWID_HOLEPUNCH_REQUEST. Session thread. */
    public void sendRaw(final byte opcode, final byte[] payload) {
        write(new org.dkf.jed2k.protocol.RawPacket((byte) 0xE3, opcode, payload));
    }

    void sendCallbackRequest(final int clientId) {
        write(new CallbackRequest(clientId));
    }

    public final String getIdentifier() {
        return identifier;
    }

    public final InetSocketAddress getAddress() {
        return address;
    }

    public boolean isHandshakeCompleted() { return handshakeCompleted; }

    public boolean isPrimary() { return primary; }

    static final int SRV_TCPFLG_COMPRESSION = 0x01;
    static final int SRV_TCPFLG_LARGEFILES = 0x100;
    static final int SRV_TCPFLG_TCPOBFUSCATION = 0x400;
    /** Client to server (CT_SERVER_FLAGS) and server to client (OP_IDCHANGE): Lugdunum's NAT callback. */
    public static final int SRVCAP_NATTRAVERSAL = 0x1000;
    /** ed2k-server: it coordinates LowID to LowID hole punches (0x60 accepted). */
    public static final int SRV_TCPFLG_LOWID_HOLEPUNCH = 0x20000;
    /** ed2k-server's hole-punch extension (both clients and the server set it). */
    public static final int SRVCAP_HOLEPUNCH_EXT = 0x100000;
    static final byte ST_NATT_TOKEN = (byte) 0xAC;
    static final byte ST_NATT_PROOF = (byte) 0xA9;
    /** Lugdunum's wake-up (TCP), the hole-punch endpoints and failure (ed2k-server). */
    public static final byte OP_NATT_WAKE = 0x37;
    public static final byte OP_HOLEPUNCH_REQUEST = 0x60;
    public static final byte OP_HOLEPUNCH_INFO = 0x61;
    public static final byte OP_HOLEPUNCH_FAIL = 0x62;
    /** eMule Qt's IPv6 extension (ipv6-spec.md §1). */
    public static final int SRV_TCPFLG_IPV6 = 0x4000;
    static final byte CT_MOD_IP_V6 = (byte) 0xAE;
    static final byte CT_MOD_SVR_IP_V6 = (byte) 0xAF;
    static final byte CT_MOD_YOUR_IP = (byte) 0xAD;
    static final byte ST_IPV6_STATUS = (byte) 0xAB;
    static final byte ST_IPV6_CALLBACK = (byte) 0xAA;
    public static final byte OP_CALLBACKREQUESTED_IPV6 = 0x26;
    public static final byte OP_IPV6_CALLBACK_REQUEST = 0x64;
    public static final byte OP_IPV6_CALLBACK_OPTIN = 0x65;

    /**
     * Publishes our files on this server (OP_OFFERFILES), as eMule does: servers that
     * know the markers get FB (complete) / FC (incomplete) instead of our address.
     */
    void offerFiles(final java.util.List<OfferedFile> files) {
        if (!handshakeCompleted) return;
        final boolean markers = (tcpFlags & SRV_TCPFLG_COMPRESSION) != 0;
        final boolean large = (tcpFlags & SRV_TCPFLG_LARGEFILES) != 0;
        final boolean reachable = !Utils.isLowId(clientId);
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int count = 0;
        final ByteBuffer b = ByteBuffer.allocate(64 * 1024).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (final OfferedFile f: files) {
            if (f.size > 0xFFFFFFFFL && !large) continue;
            b.clear();
            final byte[] name = f.name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            final byte[] type = f.type.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (name.length > 1024) continue;
            try {
                b.put(f.hash.getValue());
                if (markers) {
                    b.putInt(f.complete ? 0xFBFBFBFB : 0xFCFCFCFC).putShort((short) (f.complete ? 0xFBFB : 0xFCFC));
                } else if (reachable) {
                    b.putInt(clientId).putShort((short) session.getAdvertisedPort());
                } else {
                    b.putInt(0).putShort((short) 0);
                }
                int tags = 2 + (f.size > 0xFFFFFFFFL ? 1 : 0) + (type.length > 0 ? 1 : 0);
                b.putInt(tags);
                b.put((byte) 0x02).putShort((short) 1).put((byte) 0x01).putShort((short) name.length).put(name);   // FT_FILENAME
                b.put((byte) 0x03).putShort((short) 1).put((byte) 0x02).putInt((int) f.size);                      // FT_FILESIZE
                if (f.size > 0xFFFFFFFFL) b.put((byte) 0x03).putShort((short) 1).put((byte) 0x3A).putInt((int) (f.size >>> 32));
                if (type.length > 0) b.put((byte) 0x02).putShort((short) 1).put((byte) 0x03).putShort((short) type.length).put(type);
            } catch (java.nio.BufferOverflowException e) {
                continue;
            }
            out.write(b.array(), 0, b.position());
            count++;
        }
        final byte[] body = out.toByteArray();
        final ByteBuffer packet = ByteBuffer.allocate(4 + body.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        packet.putInt(count).put(body);
        write(new org.dkf.jed2k.protocol.RawPacket((byte) 0xE3, (byte) 0x15, packet.array()));
        log.debug("offered {} files to {}", count, identifier);
    }

    public int getClientId() { return clientId; }
}
