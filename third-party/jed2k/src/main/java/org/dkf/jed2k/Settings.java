package org.dkf.jed2k;

import org.dkf.jed2k.protocol.Hash;

public class Settings {
    public Hash userAgent = new Hash(Hash.EMULE);
    public String modName = "jed2k";
    public String clientName = "jed2k";
    public int listenPort = 4661;
    /**
     * CX-41: buffers of every TCP link and of the listening socket, in bytes; 0 = the system's
     * (Linux and Android tune them by themselves up to their own ceiling).
     */
    public int socketSendBuffer = 0;
    public int socketReceiveBuffer = 0;
    /** CX-41: TCP keep-alive on the server link (with the server ping, a dead link is seen). */
    public boolean serverKeepAlive = true;
    public int udpPort = 4662;
    public int version = 0x3c;
    public int modMajor = 0;
    public int modMinor = 0;
    public int modBuild = 0;
    public int maxFailCount = 20;
    public int maxPeerListSize = 100;
    /** eMule's limits: sources kept per file, and for all files together (0: none). */
    public int maxSourcesPerFile = 400;
    public int maxSourcesTotal = 5000;
    /** "Hard limit" set by rarity: a file gets its share of the global limit, never under 50. */
    public boolean autoHardLimit = true;
    /** Sources on local networks (10/8, 192.168/16…) accepted from exchanges (off like eMule). */
    public boolean lanSources = false;
    /** Source exchange (SX) with other clients, both ways, and the size of our answers. */
    public boolean sourceExchange = true;
    /**
     * Intelligent Chunk Selection (eMule mods): we tell clients that announce it which parts we
     * have started, read theirs, and pick parts to finish them, then spread them (see PiecePicker).
     */
    public boolean ics = true;
    /**
     * eMule 0.50 file identifiers (CT_EMULE_MISCOPTIONS2 bit 13): we announce them, answer
     * OP_MULTIPACKET_EXT2 and OP_HASHSETREQUEST2, and use them to ask clients that announce them.
     * Off: neither announced nor used (the old requests only), should a client misbehave with them.
     */
    public boolean fileIdentifiers = true;
    public int sourceExchangeMaxAnswer = 500;
    /** Dropping of useless sources: no needed part for this long (minutes, 0: never). */
    public int dropNoNeededMinutes = 30;
    /** Drop the sources whose queue is full. */
    public boolean dropFullQueue = true;
    /** Drop the sources that put us lower than this rank (0: never). */
    public int dropRankAbove = 0;
    /** Minutes a dropped source is not taken back from servers, Kad or exchanges. */
    public int droppedMemoryMinutes = 45;
    /** A4AF: 0 automatic (priority, then the rarest file), 1 the rarest file, 2 manual only. */
    public int a4afMode = 0;
    /** Connections being opened at once (eMule's "half-open" limit). */
    public int maxHalfOpen = 50;
    /** Seconds an outgoing connection may take to open. */
    public int connectTimeout = 30;
    /** Minutes between two source requests of one file to the server (eMule: 20, never less). */
    public int serverSourcesMinutes = 20;
    /** Minutes between two source exchanges with one client (eMule: 40). */
    public int sxClientMinutes = 40;
    public int minPeerReconnectTime = 10;
    public int peerConnectionTimeout = 5;
    public int sessionConnectionsLimit = 20;
    public int bufferPoolSize = 250;            // dataSize of buffer pool in blocks of 180K
    public int maxConnectionsPerSecond = 10;    // for testing purposes
    public int compressionVersion = 0;          // use 1 for activate compression
    public int serverSearchTimeout = 15;        // seconds
    public boolean reconnectoToServer = false;  // reconnect to server if connection was closed due to error

    /**
     * send ping message to server every serverPingTimeout seconds
     */
    public long serverPingTimeout = 0;

    @Override
    public String toString() {
        return "Settings{" +
                "userAgent=" + userAgent +
                ", modName='" + modName + '\'' +
                ", clientName='" + clientName + '\'' +
                ", listenPort=" + listenPort +
                ", udpPort=" + udpPort +
                ", version=" + version +
                ", modMajor=" + modMajor +
                ", modMinor=" + modMinor +
                ", modBuild=" + modBuild +
                ", maxFailCount=" + maxFailCount +
                ", maxPeerListSize=" + maxPeerListSize +
                ", minPeerReconnectTime=" + minPeerReconnectTime +
                ", peerConnectionTimeout=" + peerConnectionTimeout +
                ", sessionConnectionsLimit=" + sessionConnectionsLimit +
                ", bufferPoolSize=" + bufferPoolSize +
                ", maxConnectionsPerSecond=" + maxConnectionsPerSecond +
                ", compressionVersion=" + compressionVersion +
                ", serverSearchTimeout=" + serverSearchTimeout +
                ", serverPingTimeout=" + serverPingTimeout +
                ", reconnectToServer=" + (reconnectoToServer?"yes":"no") +
                '}';
    }
}
