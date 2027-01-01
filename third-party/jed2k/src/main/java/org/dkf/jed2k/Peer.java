package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Endpoint;

/**
 * Created by inkpot on 04.07.2016.
 * information about peer
 */
public class Peer implements Comparable<Peer> {
    private long    lastConnected   = 0;
    private long    nextConnection  = 0;
    private int     failCount       = 0;
    public boolean connectable     = false;
    private int     sourceFlag      = 0;
    private PeerConnection  connection = null;
    private final Endpoint        endpoint;
    /** Known user hash (from obfuscated source lists), needed to open an obfuscated connection. */
    public byte[] userHash = null;
    /** eMule crypt options of the source: bit 0 supported, 1 requested, 2 required. */
    public int cryptOptions = 0;
    /** When the source last answered (ms by the calendar, as it is saved for the next run; 0: never). */
    public long lastSeen = 0;
    /** It answered in this run: a date read back from a file says nothing about it. */
    public boolean answered = false;
    /** It called us (BD-13). Kept apart from the source flags, which decide who is asked first. */
    public boolean cameToUs;
    /** CX-66: when it was last called again at once after a change of network (0: never), and how often of late. */
    long recalledAt = 0;
    long recallsSince = 0;
    int recalls = 0;

    /** At most once a minute and three times in ten minutes: a network that flaps must not get us banned. */
    boolean mayRecall(long now) {
        if (recallsSince == 0 || now - recallsSince >= QueuedSources.MIN_REQUEST) {
            recallsSince = now;
            recalls = 0;
        }
        if (recalls >= 3 || (recalledAt != 0 && now - recalledAt < Time.minutes(1))) return false;
        recalledAt = now;
        recalls++;
        return true;
    }
    /** Since when the source has no part we need (ms, 0: it has some). */
    public long noNeededSince = 0;
    /** The source said its upload queue is full. */
    public boolean queueFull = false;
    /** Our place in its upload queue (0: unknown or not queued). */
    public int queueRank = 0;
    /**
     * CX-24: speed (bytes/s) this source reached for this file the last time (saved sources), and
     * its place in its queue then. They only order the connection attempts among equal sources.
     */
    public long knownSpeed = 0;
    public int knownRank = 0;
    /** Best payload speed (bytes/s) this source gave in this run, saved for the next one. */
    public long runPeakSpeed = 0;
    /** Software name and version seen in its hello (kept once disconnected). */
    public String clientName = null;
    /** Software and version seen at the last connection. */
    public String software = null;
    /** Parts it has, from its last file status (null: unknown, empty: complete). */
    public org.dkf.jed2k.protocol.BitField parts = null;
    /** Low ID source behind a server (callback needed): never connected directly. */
    public boolean lowId = false;

    public Peer(Endpoint ep) {
        assert ep != null;
        endpoint = ep;
    }

    public Peer(Endpoint ep, boolean conn, int sourceFlag) {
        assert ep != null;
        this.endpoint = ep;
        this.connectable = conn;
        this.sourceFlag = sourceFlag;
    }

    @Override
    public int compareTo(Peer o) {
        return endpoint.compareTo(o.endpoint);
    }

    @Override
    public boolean equals(Object o) {
        if (o != null && o instanceof Peer) {
            Peer other = (Peer)o;
            return endpoint.equals(other.endpoint);
        }

        return false;
    }

    @Override
    public int hashCode() {
        return endpoint.hashCode();
    }

    /** It answers now. */
    void answers() {
        lastSeen = System.currentTimeMillis();
        answered = true;
    }

    boolean hasConnection() {
        return connection != null;
    }

    public long getLastConnected() {
        return this.lastConnected;
    }

    public long getNextConnection() {
        return this.nextConnection;
    }

    public int getFailCount() {
        return this.failCount;
    }

    public boolean isConnectable() {
        return this.connectable;
    }

    public int getSourceFlag() {
        return this.sourceFlag;
    }

    public PeerConnection getConnection() {
        return this.connection;
    }

    public Endpoint getEndpoint() {
        return this.endpoint;
    }

    public void setLastConnected(long lastConnected) {
        this.lastConnected = lastConnected;
    }

    public void setNextConnection(long nextConnection) {
        this.nextConnection = nextConnection;
    }

    public void setFailCount(int failCount) {
        this.failCount = failCount;
    }

    public void setConnectable(boolean connectable) {
        this.connectable = connectable;
    }

    public void setSourceFlag(int sourceFlag) {
        this.sourceFlag = sourceFlag;
    }

    public void setConnection(PeerConnection connection) {
        this.connection = connection;
    }

    public String toString() {
        return "Peer(lastConnected=" + this.getLastConnected() + ", nextConnection=" + this.getNextConnection() + ", failCount=" + this.getFailCount() + ", connectable=" + this.isConnectable() + ", sourceFlag=" + this.getSourceFlag() + ", endpoint=" + this.getEndpoint() + ")";
    }
}
