package org.dkf.jed2k;

import org.dkf.jed2k.protocol.BitField;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.dkf.jed2k.protocol.RawPacket;
import org.slf4j.Logger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/**
 * eMule's source exchange (SX1 and SX2, versions 1 to 4): a client we download from is asked for
 * the other sources it knows (OP_REQUESTSOURCES2), and we answer the same question about the files
 * we download (OP_ANSWERSOURCES2). Same pacing as eMule: a client is asked again after 40 minutes
 * for a rare file (at most every 5 minutes per file), after 160 minutes otherwise. Everything runs
 * on the session thread.
 */
public final class SourceExchange {
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(SourceExchange.class);

    public static final byte OP_REQUESTSOURCES = (byte) 0x81;
    public static final byte OP_ANSWERSOURCES = (byte) 0x82;
    public static final byte OP_REQUESTSOURCES2 = (byte) 0x83;
    public static final byte OP_ANSWERSOURCES2 = (byte) 0x84;
    public static final byte OP_MULTIPACKET = (byte) 0x92;
    public static final int VERSION = 4;

    /** eMule: SOURCECLIENTREASKS, SOURCECLIENTREASKF, MINCOMMONPENALTY, RARE_FILE. */
    static final long CLIENT_REASK_DEFAULT = 40 * 60_000L;

    /** eMule's 40 minutes between two exchanges with one client, never less. */
    private long clientReask() { return Math.max(CLIENT_REASK_DEFAULT, session.settings.sxClientMinutes * 60_000L); }
    static final long FILE_REASK = 5 * 60_000L;
    static final int COMMON_PENALTY = 4;
    static final int RARE_FILE = 50;

    private final Session session;
    /** Last request we sent, by client and file; last request per file. */
    private final Map<String, Long> asked = new HashMap<>();
    private final Map<Hash, Long> askedFile = new HashMap<>();
    /** Last answer we gave, by client and file. */
    private final Map<String, Long> answered = new HashMap<>();

    /** Counters for the statistics screen. */
    public volatile long requestsSent, answersReceived, sourcesReceived, requestsReceived, answersSent, sourcesSent;

    SourceExchange(Session session) {
        this.session = session;
    }

    private static String key(PeerConnection c, Hash file) {
        Hash h = c.userHash();
        java.net.InetSocketAddress a = c.socketAddress();
        String who = h != null ? h.toString() : a != null ? a.getAddress().getHostAddress() : String.valueOf(c.getEndpoint());
        return who + "/" + file;
    }

    /**
     * Whether eMule's rules allow asking [c] for the sources of [t] now: -1 when not, else the
     * request to make, 0 for SX1 (OP_REQUESTSOURCES) or the SX2 version (OP_REQUESTSOURCES2).
     * Changes nothing: call [markAsked] once the request is sent.
     */
    int wantAsk(PeerConnection c, Transfer t) {
        if (!session.settings.sourceExchange || t == null) return -1;
        boolean sx2 = c.remoteSupportsSx2();
        if (!sx2 && c.remoteSx1Version() < 2) return -1;
        if (t.numSources() >= t.sourceLimit()) return -1;
        long now = Time.currentTime();
        String k = key(c, t.getHash());
        Long last = asked.get(k);
        Long lastFile = askedFile.get(t.getHash());
        long sinceClient = last == null ? Long.MAX_VALUE : now - last;
        long sinceFile = lastFile == null ? Long.MAX_VALUE : now - lastFile;
        int n = t.numSources();
        boolean ok;
        if (n <= RARE_FILE / 5) ok = sinceClient > clientReask();
        else if (n <= RARE_FILE) ok = sinceClient > clientReask() && sinceFile > FILE_REASK;
        else ok = sinceClient > clientReask() * COMMON_PENALTY && sinceFile > FILE_REASK * COMMON_PENALTY;
        if (!ok) return -1;
        return sx2 ? VERSION : 0;
    }

    /** A source request for [t] went to [c] (on its own or inside a multipacket). */
    void markAsked(PeerConnection c, Transfer t) {
        long now = Time.currentTime();
        asked.put(key(c, t.getHash()), now);
        askedFile.put(t.getHash(), now);
        log.debug("[sx] ask {} for sources of {}", c.getEndpoint(), t.getHash());
        requestsSent++;
    }

    /** Asks [c] for the sources of [t] when eMule's rules allow it. */
    boolean maybeAsk(PeerConnection c, Transfer t) {
        int v = wantAsk(c, t);
        if (v < 0) return false;
        boolean sx2 = v > 0;
        markAsked(c, t);
        byte[] h = t.getHash().getValue();
        if (sx2) {
            // inside OP_MULTIPACKET, like aMule: aMule 2.3.3 drops a lone OP_REQUESTSOURCES2 (it
            // checks its size as if it were SX1), eMule reads both forms
            byte[] payload = new byte[16 + 4];
            System.arraycopy(h, 0, payload, 0, 16);
            payload[16] = OP_REQUESTSOURCES2;
            payload[17] = VERSION;
            // two bytes of options, none defined
            c.send(new RawPacket((byte) 0xC5, OP_MULTIPACKET, payload));
        } else {
            c.send(new RawPacket((byte) 0xC5, OP_REQUESTSOURCES, h.clone()));
        }
        return true;
    }

    /** Handles the source exchange packets; false for other opcodes. */
    boolean onPacket(PeerConnection c, byte opcode, byte[] payload) {
        try {
            switch (opcode) {
                case OP_REQUESTSOURCES2:
                    if (payload.length < 19) return true;
                    onRequest(c, payload[0] & 0xFF, Arrays.copyOfRange(payload, 3, 19));
                    return true;
                case OP_REQUESTSOURCES:
                    if (payload.length < 16) return true;
                    onRequest(c, 0, Arrays.copyOfRange(payload, 0, 16));
                    return true;
                case OP_MULTIPACKET: {
                    // our own clients put the SX2 request in a multipacket (hash, then sub-packets)
                    if (payload.length < 17) return true;
                    byte[] hb = Arrays.copyOfRange(payload, 0, 16);
                    int pos = 16;
                    while (pos < payload.length) {
                        byte op = payload[pos++];
                        if (op == OP_REQUESTSOURCES2 && pos + 3 <= payload.length) {
                            onRequest(c, payload[pos] & 0xFF, hb);
                            pos += 3;
                        } else if (op == OP_REQUESTSOURCES) {
                            onRequest(c, 0, hb);
                        } else {
                            break; // other sub-packets are not used with us (no multipacket announced)
                        }
                    }
                    return true;
                }
                case OP_ANSWERSOURCES2:
                    if (payload.length < 19) return true;
                    onAnswer(c, payload[0] & 0xFF, true, ByteBuffer.wrap(payload, 1, payload.length - 1).order(ByteOrder.LITTLE_ENDIAN));
                    return true;
                case OP_ANSWERSOURCES:
                    if (payload.length < 18) return true;
                    onAnswer(c, c.remoteSx1Version(), false, ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN));
                    return true;
                default:
                    return false;
            }
        } catch (RuntimeException e) {
            log.debug("[sx] bad packet from {}: {}", c.getEndpoint(), e.toString());
            return true;
        }
    }

    private void onAnswer(PeerConnection c, int version, boolean sx2, ByteBuffer in) {
        byte[] hb = new byte[16];
        in.get(hb);
        Hash hash = Hash.fromBytes(hb);
        Transfer t = session.transfers.get(hash);
        // only answers to our own requests count (a client cannot push sources unasked)
        if (t == null || !asked.containsKey(key(c, hash))) return;
        int count = in.getShort() & 0xFFFF;
        int size = in.remaining();
        if (!sx2) {
            // SX1: the version is guessed from the size, like eMule
            if (count * 12 == size) version = 1;
            else if (count * 28 == size) version = version > 2 ? 3 : 2;
            else if (count * 29 == size) version = 4;
            else return;
        } else {
            int entry = version == 1 ? 12 : version <= 3 ? 28 : version == 4 ? 29 : -1;
            if (entry < 0 || count * entry != size) return;
        }
        answersReceived++;
        int added = 0;
        for (int i = 0; i < count; i++) {
            int id = in.getInt();
            int port = in.getShort() & 0xFFFF;
            int serverIp = in.getInt();
            int serverPort = in.getShort() & 0xFFFF;
            byte[] userHash = null;
            if (version > 1) {
                userHash = new byte[16];
                in.get(userHash);
            }
            int crypt = version >= 4 ? in.get() & 0xFF : 0;
            // version 3 and later: "hybrid" IDs (the IP in host order), so x.x.x.0 is not taken for a low ID
            int ed2kIp = version >= 3 ? Integer.reverseBytes(id) : id;
            if (port == 0) continue;
            try {
                if (Utils.isLowId(id)) {
                    final Endpoint server = new Endpoint(serverIp, serverPort);
                    if (session.requestCallback(server, id, hash) || session.requestLowToLow(server, id, hash)) added++;
                    continue;
                }
                Endpoint ep = new Endpoint(ed2kIp, port);
                if (!acceptable(ep)) continue;
                int before = t.numSources();
                t.addPeer(ep, PeerInfo.SX, userHash, crypt);
                if (t.numSources() > before) added++;
            } catch (org.dkf.jed2k.exception.JED2KException e) {
                break; // source limit reached
            }
        }
        sourcesReceived += added;
        c.onSourcesAnswered();
        log.debug("[sx] {} sources from {} for {} ({} new)", count, c.getEndpoint(), hash, added);
    }

    /** Not ourselves, not a bogon, not a LAN address unless allowed. */
    private boolean acceptable(Endpoint ep) {
        int host = Utils.ntohl(ep.getIP());
        int a = host >>> 24;
        if (host == 0 || a == 0 || a == 127 || a >= 224) return false;
        if (!session.settings.lanSources && Utils.isLocalAddress(ep)) return false;
        if (ep.getIP() == session.getClientId() && (ep.getPort() == session.getListenPort() || ep.getPort() == session.getAdvertisedPort())) return false;
        return !session.blocked(ep);
    }

    /** A request for the sources of [hb]: [version] 0 for SX1, else the SX2 version asked for. */
    void onRequest(PeerConnection c, int version, byte[] hb) {
        requestsReceived++;
        if (!session.settings.sourceExchange) return;
        Hash hash = Hash.fromBytes(hb);
        Transfer t = session.transfers.get(hash);
        UploadHandler uh = session.uploadHandler;
        boolean partial = t != null && !t.isFinished();
        if (!partial && uh == null) return;
        long now = Time.currentTime();
        String k = key(c, hash);
        Long last = answered.get(k);
        boolean rare = partial && t.numSources() <= RARE_FILE;
        long wait = rare ? clientReask() : clientReask() * COMMON_PENALTY;
        // eMule's latency margin: a client asking a little early is still answered
        if (last != null && now - last + 60_000L < wait) {
            // Anti-XS: much sooner than eMule ever asks
            if (uh != null && now - last < wait / 4) uh.onSxTooSoon(c, hash);
            return;
        }
        boolean sx2 = version > 0;
        int used = sx2 ? Math.min(version, VERSION) : c.remoteSx1Version();
        if (used < 1) return;
        List<Transfer.SourceRecord> list = new ArrayList<>();
        Endpoint requester = c.remoteListenEndpoint();
        Hash requesterHash = c.userHash();
        int max = Math.max(1, session.settings.sourceExchangeMaxAnswer);
        List<Transfer.SourceRecord> candidates = partial ? t.sources() : uh.sourcesFor(hash, c);
        for (Transfer.SourceRecord r : candidates) {
            if (r.lowId || r.endpoint == null || r.endpoint.getIP() == 0) continue;
            if (r.endpoint.equals(requester)) continue;
            if (requesterHash != null && r.userHash != null && Arrays.equals(r.userHash, requesterHash.getValue())) continue;
            if (partial) {
                // eMule sends the sources it downloads from or waits in the queue of, with parts
                boolean valid = r.connected || (r.queueRank > 0 && !r.queueFull);
                if (!valid || r.noNeededParts) continue;
                if (r.parts != null && r.parts.size() > 0 && r.parts.count() == 0) continue;
            }
            list.add(r);
            if (list.size() >= max) break;
        }
        answered.put(k, now);
        if (list.isEmpty()) return;
        int entry = used == 1 ? 12 : used <= 3 ? 28 : 29;
        ByteBuffer out = ByteBuffer.allocate((sx2 ? 1 : 0) + 16 + 2 + list.size() * entry).order(ByteOrder.LITTLE_ENDIAN);
        if (sx2) out.put((byte) used);
        out.put(hb);
        out.putShort((short) list.size());
        for (Transfer.SourceRecord r : list) {
            int ip = r.endpoint.getIP();
            out.putInt(used >= 3 ? Integer.reverseBytes(ip) : ip);
            out.putShort((short) r.endpoint.getPort());
            out.putInt(0);
            out.putShort((short) 0);
            if (used >= 2) out.put(r.userHash != null && r.userHash.length == 16 ? r.userHash : new byte[16]);
            if (used >= 4) out.put((byte) (r.cryptOptions & 0x07));
        }
        answersSent++;
        sourcesSent += list.size();
        log.debug("[sx] {} sources sent to {} for {}", list.size(), c.getEndpoint(), hash);
        c.send(new RawPacket((byte) 0xC5, sx2 ? OP_ANSWERSOURCES2 : OP_ANSWERSOURCES, out.array()));
    }

    /** Forgets entries older than the longest wait (called now and then). */
    void prune(long now) {
        long horizon = clientReask() * COMMON_PENALTY + 60_000L;
        asked.values().removeIf(v -> now - v > horizon);
        answered.values().removeIf(v -> now - v > horizon);
        askedFile.values().removeIf(v -> now - v > horizon);
    }
}
