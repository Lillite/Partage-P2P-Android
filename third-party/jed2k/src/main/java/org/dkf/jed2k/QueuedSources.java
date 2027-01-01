package org.dkf.jed2k;

import org.dkf.jed2k.kad.DhtTracker;
import org.dkf.jed2k.protocol.BitField;
import org.dkf.jed2k.protocol.Endpoint;
import org.dkf.jed2k.protocol.Hash;
import org.slf4j.Logger;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Sources that put us in their waiting queue (OP_QUEUERANKING), as eMule's downloader keeps
 * them (DS_ONQUEUE): we stay known to them by asking again every 29 minutes, over UDP
 * (OP_REASKFILEPING, answered by OP_REASKACK with our rank) when they have a UDP port, else by
 * reconnecting over TCP. When our turn comes the source connects to us and sends
 * OP_ACCEPTUPLOADREQ; its hello (user hash) ties the connection back to the right file.
 * Firewalled, nobody can connect to us: the TCP connection is then kept open while we wait
 * (eMule does the same for low IDs), up to {@link #MAX_KEPT} of them.
 * Every method runs on the session thread.
 */
public class QueuedSources {
    private static final Logger log = org.slf4j.LoggerFactory.getLogger(QueuedSources.class);
    /** eMule's FILEREASKTIME. */
    public static final long REASK_DEFAULT = Time.minutes(29);
    /** Wait between two asks; tests shorten it. */
    public static volatile long REASK = REASK_DEFAULT;
    /**
     * Spread Request (ScarAngel, StulleMule): each reask waits 29 min plus up to 2 random minutes,
     * so that hundreds of sources are not asked in the same second. Never sooner than eMule.
     */
    public static final long SPREAD = Time.minutes(2);
    /** eMule's MIN_REQUESTTIME: never ask a source twice within 10 minutes. */
    public static final long MIN_REQUEST = Time.minutes(10);

    /** The random part: 2 minutes, or a tenth of the reask time when it is shorter (tests). */
    static long spread() { return Math.max(1, Math.min(SPREAD, REASK / 10)); }

    public static long reaskAfter() {
        return REASK + java.util.concurrent.ThreadLocalRandom.current().nextLong(spread());
    }

    /** Wait for an OP_REASKACK before trying again. */
    private static final long UDP_WAIT = Time.seconds(30);
    private static final int UDP_TRIES = 3;
    public static final int MAX_KEPT = 30;
    private static final int MAX = 2000;

    public static final byte OP_REASKFILEPING = (byte) 0x90;
    public static final byte OP_REASKACK = (byte) 0x91;
    public static final byte OP_FILENOTFOUND = (byte) 0x92;
    public static final byte OP_QUEUEFULL = (byte) 0x93;

    /** One source holding us in its queue. */
    public static final class Entry {
        public final Hash userHash;
        public Hash transfer;
        public Endpoint endpoint;
        public int udpPort;
        public int udpVersion;
        public int rank;
        public long since;
        public long nextReask;
        public int tries;
        /** Last OP_REASKACK (0: none yet). */
        public long lastAck;
        public int acks;
        /** True while we wait for an OP_REASKACK. */
        boolean waiting;
        /** Kept TCP connection (we are firewalled), or null. */
        PeerConnection kept;
        Peer peer;

        /** Reasks sent over the kept TCP connection. */
        public int tcpReasks;

        Entry(Hash userHash) { this.userHash = userHash; }

        /** True while the TCP connection is kept open (we are not reachable). */
        public boolean isKept() { return kept != null && !kept.isDisconnecting(); }
    }

    private final Session session;
    private final Map<Hash, Entry> entries = new HashMap<>();

    QueuedSources(Session session) { this.session = session; }

    /** {@link #onRanking}: the source is not remembered (no user hash, no transfer, list full). */
    static final int NOT_QUEUED = 0;
    /** {@link #onRanking}: remembered; the connection need not stay open (the source connects back). */
    static final int QUEUED = 1;
    /** {@link #onRanking}: remembered; the connection must stay open (we are not reachable). */
    static final int KEPT = 2;

    /** OP_QUEUERANKING on [c]: remember the source; one of NOT_QUEUED, QUEUED, KEPT. */
    synchronized int onRanking(PeerConnection c, Transfer t, int rank) {
        Hash uh = c.userHash();
        if (uh == null || t == null) return NOT_QUEUED;
        long now = Time.currentTime();
        Entry e = entries.get(uh);
        if (e == null) {
            if (entries.size() >= MAX) return NOT_QUEUED;
            e = new Entry(uh);
            e.since = now;
            entries.put(uh, e);
        }
        e.transfer = t.getHash();
        e.endpoint = c.remoteListenEndpoint();
        e.udpPort = c.remoteUdpPort();
        e.udpVersion = c.remoteUdpVersion();
        e.rank = rank;
        e.tries = 0;
        e.waiting = false;
        e.nextReask = now + reaskAfter();
        e.peer = t.listedPeer(c);
        // no new TCP connection before the next reask
        noConnectionYet(e);
        for (Peer p : new Peer[]{e.peer, c.getPeer()}) {
            if (p == null) continue;
            p.queueRank = rank;
            p.queueFull = false;
        }
        boolean keep = !session.isReachable() && (e.kept == c || keptCount() < MAX_KEPT);
        e.kept = keep ? c : null;
        log.debug("[queue] {} rank {} for {}{}", e.endpoint, rank, t.getHash(), keep ? " (connection kept)" : "");
        return keep ? KEPT : QUEUED;
    }

    /**
     * The source just told us where we stand: no TCP connection before the next reask. An answer over UDP
     * left the date of the last one, so the source was asked again over TCP within a minute (VT-E20).
     * Not before every UDP try either: {@link #tick} allows it as soon as they all failed.
     */
    private static void noConnectionYet(Entry e) {
        if (e.peer != null) e.peer.setNextConnection(e.nextReask + UDP_TRIES * UDP_WAIT + Time.minutes(1));
    }

    private int keptCount() {
        int n = 0;
        for (Entry e : entries.values()) if (e.kept != null && !e.kept.isDisconnecting()) n++;
        return n;
    }

    /** The transfer an incoming client (its user hash from the hello) had queued us for, or null. */
    synchronized Hash transferFor(Hash userHash) {
        Entry e = entries.get(userHash);
        return e == null ? null : e.transfer;
    }

    /** OP_ACCEPTUPLOADREQ came: the source is no longer a queue. */
    synchronized void served(Hash userHash) {
        Entry e = entries.remove(userHash);
        if (e != null && e.peer != null) e.peer.setNextConnection(0);
    }

    synchronized void forget(Hash transfer) {
        entries.values().removeIf(e -> e.transfer.equals(transfer));
    }

    public synchronized List<Entry> snapshot() {
        return new ArrayList<>(entries.values());
    }

    public int size() { return entries.size(); }

    /**
     * Our public address changed (Wi-Fi to mobile data): a source knows us by our old address,
     * so a UDP reask from the new one finds nothing. Every source is asked again over TCP, as
     * StulleMule and eMule's "reask sources after IP change" do, but not before 10 minutes
     * since the last ask (else mods ban for asking too often). Returns how many sources.
     */
    public synchronized int onAddressChanged(long now) {
        int n = 0;
        for (Entry e : entries.values()) {
            if (e.kept != null) { e.kept.closeQuietly(); e.kept = null; }
            long lastAsk = e.nextReask - REASK - spread();
            e.nextReask = Math.max(now, Math.min(e.nextReask, lastAsk + MIN_REQUEST + spread()));
            e.tries = UDP_TRIES;
            n++;
        }
        return n;
    }

    /** About once a second. */
    synchronized void tick(long now) {
        Iterator<Entry> it = entries.values().iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            Transfer t = session.transfers.get(e.transfer);
            if (t == null || t.isFinished() || t.isPaused() || t.isAborted()) {
                if (e.kept != null) e.kept.closeQuietly();
                it.remove();
                continue;
            }
            if (now < e.nextReask) continue;
            if (e.kept != null) {
                if (!e.kept.isDisconnecting()) {
                    // reask over the open connection: the source answers with our new rank
                    e.kept.reaskOverTcp();
                    e.tcpReasks++;
                    e.nextReask = now + reaskAfter();
                    continue;
                }
                e.kept = null;
            }
            DhtTracker udp = session.getDhtTracker();
            if (e.udpPort > 0 && udp != null && e.tries < UDP_TRIES) {
                e.tries++;
                e.waiting = true;
                e.nextReask = now + UDP_WAIT;
                udp.sendClientUdp(OP_REASKFILEPING, reaskPing(t, e.udpVersion), new InetSocketAddress(Utils.int2Address(e.endpoint.getIP()), e.udpPort));
                continue;
            }
            // no UDP, or no answer: ask again over TCP
            if (e.peer != null) e.peer.setNextConnection(0);
            it.remove();
        }
    }

    /** OP_REASKFILEPING as eMule writes it for a source of UDP version [v]. */
    static byte[] reaskPing(Transfer t, int v) {
        BitField parts = t.partStatus();
        ByteBuffer b = ByteBuffer.allocate(16 + 2 + (parts.size() + 7) / 8 + 2).order(ByteOrder.LITTLE_ENDIAN);
        b.put(t.getHash().getValue());
        // eMule's part count is one more when the size is a multiple of the part size; another count is refused
        if (v > 3) parts.putEd2k(b, (int) (t.size() / Constants.PIECE_SIZE) + 1);
        if (v > 2) b.putShort((short) Math.min(0xFFFF, t.completeSources()));
        byte[] out = new byte[b.position()];
        b.flip();
        b.get(out);
        return out;
    }

    /** Client UDP from a source (session thread). True when it was one of ours. */
    synchronized boolean onUdp(byte opcode, byte[] payload, InetSocketAddress from) {
        Entry e = find(from);
        if (e == null) return false;
        long now = Time.currentTime();
        switch (opcode) {
            case OP_REASKACK: {
                ByteBuffer b = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                try {
                    // our UDP version is 4: the source puts its part status first
                    BitField parts = new BitField();
                    // the rank is always the last two bytes: never one more byte of parts
                    b.limit(Math.max(2, payload.length - 2));
                    parts.getEd2k(b);
                    b.limit(payload.length);
                    if (b.remaining() >= 2) e.rank = b.getShort() & 0xFFFF;
                    Transfer t = session == null ? null : session.transfers.get(e.transfer);
                    if (t != null) parts.onlyFirst(t.numPieces());
                    if (e.peer != null && parts.size() > 0) e.peer.parts = parts;
                } catch (Exception ex) {
                    if (payload.length >= 2) e.rank = ByteBuffer.wrap(payload, payload.length - 2, 2).order(ByteOrder.LITTLE_ENDIAN).getShort() & 0xFFFF;
                }
                e.tries = 0;
                e.waiting = false;
                e.nextReask = now + reaskAfter();
                noConnectionYet(e);
                e.lastAck = now;
                e.acks++;
                if (e.peer != null) { e.peer.queueRank = e.rank; e.peer.queueFull = false; e.peer.answers(); }
                log.debug("[queue] {} reask ack, rank {}", from, e.rank);
                return true;
            }
            case OP_QUEUEFULL:
                if (e.peer != null) { e.peer.queueFull = true; e.peer.answers(); }
                e.tries = 0;
                e.waiting = false;
                e.nextReask = now + reaskAfter();
                noConnectionYet(e);
                return true;
            case OP_FILENOTFOUND:
                entries.remove(e.userHash);
                if (e.peer != null) e.peer.setFailCount(e.peer.getFailCount() + 11);
                return true;
            default:
                return false;
        }
    }

    private Entry find(InetSocketAddress from) {
        int ip = Endpoint.fromInet(from).getIP();
        for (Entry e : entries.values()) {
            if (e.endpoint != null && e.endpoint.getIP() == ip && e.udpPort == from.getPort()) return e;
        }
        return null;
    }
}
