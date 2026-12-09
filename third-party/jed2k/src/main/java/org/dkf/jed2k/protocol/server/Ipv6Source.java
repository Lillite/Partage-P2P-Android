package org.dkf.jed2k.protocol.server;

/**
 * A source given by its IPv6 inside a classic source list (eMule Qt's IPv6 extension, ClientID
 * 0xFFFFFFFF followed by 16 address bytes, always last in the record). It is dialled directly:
 * no server, no callback.
 */
public final class Ipv6Source {
    /** The sentinel ClientID of such a record. */
    public static final int SENTINEL = 0xFFFFFFFF;

    public final byte[] address;
    public final int port;
    public final int cryptOptions;
    public final byte[] userHash;

    public Ipv6Source(byte[] address, int port, int cryptOptions, byte[] userHash) {
        this.address = address;
        this.port = port;
        this.cryptOptions = cryptOptions;
        this.userHash = userHash;
    }
}
